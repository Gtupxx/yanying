package com.yanying.cloak.test;

import com.yanying.cloak.core.Sbf;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * 桌面 JVM 交叉验证：SBF2 文件加密与变电站 APK 页面里的 JS 逐字节一致。
 * 基准向量由原版 WebCrypto 代码用固定 salt/iv 生成后硬编码。
 */
public class SbfCheck {

    static int pass = 0, fail = 0;

    static void check(String name, boolean ok, String extra) {
        if (ok) pass++;
        else fail++;
        System.out.printf("%s  %s%s%n", ok ? "PASS" : "FAIL", name,
                extra.isEmpty() ? "" : "  [" + extra + "]");
    }

    static void check(String name, boolean ok) {
        check(name, ok, "");
    }

    static byte[] unhex(String s) {
        byte[] b = new byte[s.length() / 2];
        for (int i = 0; i < b.length; i++) {
            b[i] = (byte) Integer.parseInt(s.substring(i * 2, i * 2 + 2), 16);
        }
        return b;
    }

    static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length * 2);
        for (byte x : b) sb.append(String.format("%02x", x & 0xFF));
        return sb.toString();
    }

    static final String PLAIN_HEX = "68656c6c6f20e58f98e794b5e7ab992066696c65203031323334353637383920f09f9a8020656e64";
    static final String SALT_HEX = "0102030405060708090a0b0c0d0e0f10";
    static final String IV_HEX = "a0a1a2a3a4a5a6a7a8a9aaab";

    static final String[] IDS = {"builtin", "pass", "embed", "passembed", "unicode"};
    static final String[] PASSES = {"", "abc123", "", "abc123", "密钥🔑"};
    /** 加密时实际传入的口令（embed 用例把固定 22 位口令当密钥传进去，便于逐字节比对） */
    static final String[] ENC_PASSES = {"", "abc123", "ABCDEFGHJKLMNPQRSTUVWX", "abc123", "密钥🔑"};
    static final boolean[] EMBED = {false, false, true, true, false};
    static final String[] CIPHERS = {
            "53424632020000000102030405060708090a0b0c0d0e0f1000000000a0a1a2a3a4a5a6a7a8a9aaab0000000864656d6f2e7478740000000000000028e44ead37d62676ac070b5c402c2c660e4989e3973aa069919e4a9e84ed43feb5558e0e487ec896bd94da2cca76e0fc0d7c24f70dbdfcfc5e",
            "53424632020200000102030405060708090a0b0c0d0e0f1000030d40a0a1a2a3a4a5a6a7a8a9aaab0000000864656d6f2e74787400000000000000285abf61c4c96ca36e673c9ba3eec6c21ad7bf111d40c61ec536b4322dc049a698a28f228f63b394421ec3f71445403ef42d9da07ada1f2b88",
            "53424632020600000102030405060708090a0b0c0d0e0f1000030d40a0a1a2a3a4a5a6a7a8a9aaab0000000864656d6f2e7478740000000000000028001641424344454647484a4b4c4d4e50515253545556575864654d0d238db8ca21d9705d9b770800a357621f8f57eb5349fe80a94a41b6605378c0a14885c1c948c4ba210101a52ca43fd596065d2bc4",
            "53424632020600000102030405060708090a0b0c0d0e0f1000030d40a0a1a2a3a4a5a6a7a8a9aaab0000000864656d6f2e747874000000000000002800066162633132335abf61c4c96ca36e673c9ba3eec6c21ad7bf111d40c61ec536b4322dc049a698a28f228f63b39442c219885f748752a61805b4c922781b5c",
            "53424632020200000102030405060708090a0b0c0d0e0f1000030d40a0a1a2a3a4a5a6a7a8a9aaab0000000864656d6f2e7478740000000000000028ca20cd146909e9e8684584549bcc432bebcced475a4533b6730dc77ef18879d31eed502233f5f97f93e698528fa46c8c48aa1b4d962b8d46"
    };

    public static void main(String[] args) throws Exception {
        final byte[] plain = unhex(PLAIN_HEX);
        final byte[] salt = unhex(SALT_HEX);
        final byte[] iv = unhex(IV_HEX);

        for (int i = 0; i < IDS.length; i++) {
            byte[] expect = unhex(CIPHERS[i]);

            // Java 加密 -> 与 JS 逐字节一致
            ByteArrayOutputStream enc = new ByteArrayOutputStream();
            Sbf.Result r = Sbf.encrypt(new ByteArrayInputStream(plain), plain.length,
                    "demo.txt", ENC_PASSES[i], EMBED[i], false, enc, null, salt, iv);
            check("加密 == JS 输出 " + IDS[i], Arrays.equals(enc.toByteArray(), expect),
                    enc.size() + " vs " + expect.length);
            check("  flags " + IDS[i], r.flags == (expect[5] & 0xFF));
            check("  cipherSize 一致 " + IDS[i],
                    Sbf.cipherSize("demo.txt", plain.length, r.embeddedKey) == expect.length);

            // Java 解密 JS 输出
            ByteArrayOutputStream dec = new ByteArrayOutputStream();
            Sbf.Result d = Sbf.decrypt(new ByteArrayInputStream(expect), expect.length,
                    EMBED[i] ? "" : PASSES[i], dec, null);
            check("解密 JS 输出 " + IDS[i], Arrays.equals(dec.toByteArray(), plain),
                    "name=" + d.name + " size=" + d.size);
            check("  还原文件名 " + IDS[i], "demo.txt".equals(d.name));
        }

        // 带 VOVO 头
        {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            Sbf.Result r = Sbf.encrypt(new ByteArrayInputStream(plain), plain.length,
                    "demo.txt", "abc123", true, true, out, null, salt, iv);
            byte[] vovo = out.toByteArray();
            check("VOVO 头 16 字节", vovo.length == 16 + unhex(CIPHERS[3]).length);
            check("VOVO 魔数", (vovo[0] & 0xFF) == 'V' && (vovo[1] & 0xFF) == 'O'
                    && (vovo[2] & 0xFF) == 'V' && (vovo[3] & 0xFF) == 'O');
            check("VOVO 识别", Sbf.detect(vovo, 36) == Sbf.DETECT_VOVO);
            ByteArrayOutputStream dec = new ByteArrayOutputStream();
            Sbf.decrypt(new ByteArrayInputStream(vovo), vovo.length, "", dec, null);
            check("VOVO 自动读包内密钥解密", Arrays.equals(dec.toByteArray(), plain));
        }

        // 错误与边界
        {
            byte[] cipher = unhex(CIPHERS[1]);
            try {
                Sbf.decrypt(new ByteArrayInputStream(cipher), cipher.length, "wrong",
                        new ByteArrayOutputStream(), null);
                check("错误密钥报错", false, "没抛异常");
            } catch (Sbf.SbfException e) {
                check("错误密钥文案", "密钥不对，或文件已损坏".equals(e.getMessage()), e.getMessage());
            }
            try {
                Sbf.decrypt(new ByteArrayInputStream(cipher), cipher.length, "",
                        new ByteArrayOutputStream(), null);
                check("缺密钥报错", false, "没抛异常");
            } catch (Sbf.SbfException e) {
                check("缺密钥文案", "需要输入加密时使用的密钥".equals(e.getMessage()), e.getMessage());
            }
            byte[] trunc = Arrays.copyOf(cipher, cipher.length - 3);
            try {
                Sbf.decrypt(new ByteArrayInputStream(trunc), trunc.length, "abc123",
                        new ByteArrayOutputStream(), null);
                check("截断报错", false, "没抛异常");
            } catch (Sbf.SbfException e) {
                check("截断文案", "文件不完整，可能传输时被截断".equals(e.getMessage()), e.getMessage());
            }
            byte[] bad = cipher.clone();
            bad[bad.length - 1] ^= 1;
            try {
                Sbf.decrypt(new ByteArrayInputStream(bad), bad.length, "abc123",
                        new ByteArrayOutputStream(), null);
                check("篡改报错", false, "没抛异常");
            } catch (Sbf.SbfException e) {
                check("篡改文案", "密钥不对，或文件已损坏".equals(e.getMessage()), e.getMessage());
            }
            byte[] plainFile = "just a normal file".getBytes(StandardCharsets.UTF_8);
            check("普通文件识别", Sbf.detect(plainFile, plainFile.length) == Sbf.DETECT_PLAIN);
            byte[] part = new byte[40];
            part[0] = 'S'; part[1] = 'B'; part[2] = 'F'; part[3] = 'V';
            check("分卷识别", Sbf.detect(part, 40) == Sbf.DETECT_PART);
        }

        // 随机口令格式
        {
            String k = Sbf.randomKey(20);
            check("随机口令 20 位", k.length() == 20);
            boolean ok = true;
            for (int i = 0; i < k.length(); i++) {
                if ("ABCDEFGHJKLMNPQRSTUVWXYZ23456789".indexOf(k.charAt(i)) < 0) ok = false;
            }
            check("随机口令字符集", ok, k);

            // embed + 留空口令：自动生成并写进文件，解密无需口令
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            Sbf.Result r = Sbf.encrypt(new ByteArrayInputStream(plain), plain.length,
                    "demo.txt", "", true, true, out, null);
            check("自动生成嵌入口令", r.embeddedKey != null && r.embeddedKey.length() == 20,
                    String.valueOf(r.embeddedKey));
            ByteArrayOutputStream dec = new ByteArrayOutputStream();
            Sbf.decrypt(new ByteArrayInputStream(out.toByteArray()), out.size(), "", dec, null);
            check("自动嵌入口令可解密", Arrays.equals(dec.toByteArray(), plain));
        }

        // 空文件
        {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            Sbf.encrypt(new ByteArrayInputStream(new byte[0]), 0, "empty.bin", "",
                    false, true, out, null);
            byte[] enc = out.toByteArray();
            ByteArrayOutputStream dec = new ByteArrayOutputStream();
            Sbf.Result r = Sbf.decrypt(new ByteArrayInputStream(enc), enc.length, "", dec, null);
            check("空文件往返", dec.size() == 0 && r.size == 0 && "empty.bin".equals(r.name));
        }

        // 跨块（4MB + 123）往返
        {
            byte[] big = new byte[Sbf.CHUNK + 123];
            for (int i = 0; i < big.length; i++) big[i] = (byte) (i * 31 + 7);
            long t0 = System.currentTimeMillis();
            ByteArrayOutputStream out = new ByteArrayOutputStream(big.length + 256);
            Sbf.encrypt(new ByteArrayInputStream(big), big.length, "big.bin", "pw",
                    false, true, out, null);
            ByteArrayOutputStream dec = new ByteArrayOutputStream(big.length);
            Sbf.Result r = Sbf.decrypt(new ByteArrayInputStream(out.toByteArray()), out.size(),
                    "pw", dec, null);
            long ms = System.currentTimeMillis() - t0;
            check("跨块往返 (" + big.length + " B)", Arrays.equals(dec.toByteArray(), big),
                    ms + "ms");
            check("跨块大小", r.size == big.length);
        }

        System.out.printf("%n===== %d passed, %d failed =====%n", pass, fail);
        if (fail > 0) System.exit(1);
    }
}
