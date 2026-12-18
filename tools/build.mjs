// 掩影 APK 构建脚本：aapt2 -> javac -> d8 -> repack -> zipalign -> apksigner
import fs from 'node:fs';
import path from 'node:path';
import { spawn } from 'node:child_process';
import { repack } from './zip.mjs';

const ROOT = path.resolve(import.meta.dirname, '..');
const HOME = process.env.USERPROFILE || process.env.HOME;
const SDK = path.join(ROOT, '..', 'tools', 'android-sdk');
const JAVA_HOME = process.env.JAVA_HOME || 'C:/Program Files/Microsoft/jdk-21.0.10.7-hotspot';
const BT = path.join(SDK, 'build-tools', '34.0.0');
const JAR_ANDROID = path.join(SDK, 'platforms', 'android-34', 'android.jar');
const EXE = (n) => path.join(JAVA_HOME, 'bin', n + '.exe');

// build-tools 34 自带的 R8 8.2.2-dev 对「捕获外部实例的匿名类」会崩，优先用新版 d8
const D8_JAR = (() => {
  const base = path.join(ROOT, '..', 'tools', 'd8new');
  const found = [];
  const walk = (d) => {
    if (!fs.existsSync(d)) return;
    for (const e of fs.readdirSync(d, { withFileTypes: true })) {
      const p = path.join(d, e.name);
      if (e.isDirectory()) walk(p);
      else if (e.name === 'd8.jar') found.push(p);
    }
  };
  walk(base);
  return found[0] || path.join(BT, 'lib', 'd8.jar');
})();
const BUILD = path.join(ROOT, 'build');
const MIN_SDK = 26, TARGET_SDK = 34;

// 版本号唯一来源：项目根目录的 VERSION 文件
const VERSION_TEXT = fs.readFileSync(path.join(ROOT, 'VERSION'), 'utf8');
const VERSION_NAME = (VERSION_TEXT.match(/^versionName=(.+)$/m) || [, '0.0.0'])[1].trim();
const VERSION_CODE = parseInt((VERSION_TEXT.match(/^versionCode=(\d+)$/m) || [, '1'])[1], 10);

function run(cmd, args, { quiet = false } = {}) {
  return new Promise((resolve, reject) => {
    const p = spawn(cmd, args, { stdio: quiet ? 'ignore' : 'inherit' });
    p.on('error', reject);
    p.on('exit', (code) => (code === 0 ? resolve() : reject(new Error(`${path.basename(cmd)} exit ${code}`))));
  });
}
const java = (args, o) => run(EXE('java'), args, o);

function walk(dir, ext, acc = []) {
  if (!fs.existsSync(dir)) return acc;
  for (const e of fs.readdirSync(dir, { withFileTypes: true })) {
    const p = path.join(dir, e.name);
    if (e.isDirectory()) walk(p, ext, acc);
    else if (e.name.endsWith(ext)) acc.push(p);
  }
  return acc;
}

const t0 = Date.now();
function step(s) { console.log(`\n\x1b[36m▶ ${s}\x1b[0m`); }
console.log(`  ${VERSION_NAME} (${VERSION_CODE})`);

// 0. 清理
step('清理 build/');
fs.rmSync(BUILD, { recursive: true, force: true });
for (const d of ['gen', 'classes', 'dex']) fs.mkdirSync(path.join(BUILD, d), { recursive: true });

// 1. 编译资源
step('aapt2 compile');
const resZip = path.join(BUILD, 'res.zip');
await run(path.join(BT, 'aapt2.exe'), [
  'compile', '--dir', path.join(ROOT, 'res'), '-o', resZip,
]);

// 2. 链接资源 -> base.apk (+ R.java)
step('aapt2 link');
const baseApk = path.join(BUILD, 'base.apk');
await run(path.join(BT, 'aapt2.exe'), [
  'link', '-o', baseApk,
  '-I', JAR_ANDROID,
  '--manifest', path.join(ROOT, 'AndroidManifest.xml'),
  '-R', resZip,
  '--auto-add-overlay',
  '--java', path.join(BUILD, 'gen'),
  '--min-sdk-version', String(MIN_SDK),
  '--target-sdk-version', String(TARGET_SDK),
  '--version-code', String(VERSION_CODE),
  '--version-name', VERSION_NAME,
]);

// 3. javac
step('javac');
const sources = [...walk(path.join(ROOT, 'src'), '.java'), ...walk(path.join(BUILD, 'gen'), '.java')];
const argFile = path.join(BUILD, 'javac.args');
fs.writeFileSync(argFile, sources.map((s) => '"' + s.replace(/\\/g, '\\\\') + '"').join('\n'), 'utf8');
console.log(`  ${sources.length} 个源文件`);
// 注意：这里用 -classpath 而不是 -bootclasspath。
// 用 bootclasspath 时 java.lang 来自 android.jar，缺少 LambdaMetafactory，lambda 编译不过。
// 用 classpath 时 java.* 来自 JDK，lambda 走 invokedynamic，由 d8 脱糖成匿名类。
await run(EXE('javac'), [
  '-J-Duser.language=en', '-J-Duser.country=US',
  '-encoding', 'UTF-8',
  '-source', '8', '-target', '8',
  '-classpath', JAR_ANDROID,
  '-d', path.join(BUILD, 'classes'),
  '-nowarn',
  '@' + argFile,
]);

// 4. jar + d8
step('d8 (dex)');
const clsJar = path.join(BUILD, 'classes.jar');
await run(EXE('jar'), ['cf', clsJar, '-C', path.join(BUILD, 'classes'), '.']);
await java([
  '-cp', D8_JAR,
  'com.android.tools.r8.D8',
  '--release', '--min-api', String(MIN_SDK),
  '--lib', JAR_ANDROID,
  '--output', path.join(BUILD, 'dex'),
  clsJar,
]);
const dexFile = path.join(BUILD, 'dex', 'classes.dex');
console.log(`  classes.dex ${(fs.statSync(dexFile).size / 1024).toFixed(1)} KB`);

// 5. 打包
step('repack (加入 classes.dex)');
const unsigned = path.join(BUILD, 'unsigned.apk');
fs.writeFileSync(unsigned, repack(baseApk, { 'classes.dex': fs.readFileSync(dexFile) }));

// 6. 对齐
step('zipalign');
const aligned = path.join(BUILD, 'aligned.apk');
await run(path.join(BT, 'zipalign.exe'), ['-f', '-p', '4', unsigned, aligned]);

// 7. 签名
step('apksigner');
const ks = path.join(ROOT, 'keystore.jks');
if (!fs.existsSync(ks)) {
  console.log('  生成签名密钥 keystore.jks（密码 yanying）');
  await run(EXE('keytool'), [
    '-genkeypair', '-keystore', ks, '-alias', 'yanying',
    '-keyalg', 'RSA', '-keysize', '2048', '-validity', '10950',
    '-storepass', 'yanying', '-keypass', 'yanying',
    '-dname', 'CN=YanYing, OU=Studio, O=YanYing, L=Shenzhen, ST=Guangdong, C=CN',
  ], { quiet: true });
}
const finalApk = path.join(BUILD, `yanying-${VERSION_NAME}.apk`);
await java([
  '-jar', path.join(BT, 'lib', 'apksigner.jar'), 'sign',
  '--ks', ks, '--ks-pass', 'pass:yanying', '--key-pass', 'pass:yanying',
  '--v1-signing-enabled', 'true', '--v2-signing-enabled', 'true', '--v3-signing-enabled', 'true',
  '--out', finalApk, aligned,
]);

step('完成');
const kb = fs.statSync(finalApk).size / 1024;
console.log(`\n  APK: ${finalApk}`);
console.log(`  大小: ${kb.toFixed(0)} KB (${(kb / 1024).toFixed(2)} MB)`);
console.log(`  耗时: ${((Date.now() - t0) / 1000).toFixed(1)} s`);
