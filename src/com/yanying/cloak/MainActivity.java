package com.yanying.cloak;

import android.app.Activity;
import android.content.ClipData;
import android.content.Intent;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.text.InputType;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.yanying.cloak.core.Hilbert;
import com.yanying.cloak.core.KeyedScramble;
import com.yanying.cloak.core.Sbf;
import com.yanying.cloak.core.Stego;
import com.yanying.cloak.io.Bitmaps;
import com.yanying.cloak.io.CacheProvider;
import com.yanying.cloak.io.Png;
import com.yanying.cloak.io.Streams;
import com.yanying.cloak.ui.ActionButton;
import com.yanying.cloak.ui.AlbumCell;
import com.yanying.cloak.ui.Aurora;
import com.yanying.cloak.ui.Chips;
import com.yanying.cloak.ui.Kit;
import com.yanying.cloak.ui.Preview;
import com.yanying.cloak.ui.Snack;
import com.yanying.cloak.ui.VideoDialog;
import com.yanying.cloak.ui.ViewerDialog;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {

    private static final int REQ_SRC = 11;
    private static final int REQ_STEGO_IMG = 12;
    private static final int REQ_PAYLOAD = 13;
    private static final int REQ_COVER = 14;
    private static final int REQ_SAVE = 15;
    private static final int REQ_FILE = 16;

    private static final int MAX_ITEMS = 40;

    private FrameLayout root;
    private LinearLayout content;

    private Chips tabs, dirB, fmt, bitsChips, algoChips, embedChips;

    private LinearLayout panelA, panelB, panelC, bitsBlock, resultCard, albumBox, coverRow, scKeyBlock;
    private Preview pvSrc, pvStegoImg, pvPayload, pvResult, pvFile;
    private TextView coverValue, capText, hintA, hintB, hintC, resultTitle, resultInfo, albumTitle, reselBtn, fmtNote;
    private EditText pw, scKey, fileKey;

    private ActionButton actScramble, actUnscramble, actStego, actFile;
    private ActionButton busyBtn;

    private final ArrayList<Uri> srcUris = new ArrayList<>();
    private final ArrayList<Item> items = new ArrayList<>();
    private int srcIndex = 0;   // 当前预览第几张
    private int srcGen = 0;     // 防止快速滑动时旧解码结果覆盖新图
    /** 预览位图缓存：当前页 + 左右各一张，翻页跟手时才有图可露。位图所有权归这里 */
    private final java.util.HashMap<Integer, Bitmap> srcCache = new java.util.HashMap<>();
    private final java.util.HashSet<Integer> prefetching = new java.util.HashSet<>();

    private Uri stegoImageUri, payloadUri, coverUri;
    private String payloadName = "";
    private long payloadSize = -1;
    private Bitmap coverThumb;

    /** 文件加密面板选中的文件 */
    private Uri docUri;
    private String docName = "";
    private long docSize = -1;
    private boolean docLocked;
    private boolean docPart;
    private boolean docDetecting;

    private byte[] outBytes;
    /** 大结果（几百 MB 的 PNG）写成缓存文件，避免占用 Java 堆 */
    private java.io.File outFile;
    private String outName, outMime;
    private File videoFile;

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());

    /** 最近一次有进展的时间，用于超时自愈 */
    private long lastProgressAt;

    /**
     * 看门狗：万一后台任务被系统中断/异常吞掉，界面也不会永久卡在“处理中”。
     * 60 秒没有任何进展就强制恢复。
     */
    private final Runnable watchdog = new Runnable() {
        @Override
        public void run() {
            if (busyBtn == null) return;
            if (System.currentTimeMillis() - lastProgressAt < 60_000L) {
                ui.postDelayed(this, 5_000);
                return;
            }
            setBusy(null);
            refreshAll();
            snack("操作超过 60 秒没有进展，已恢复，请重试", true);
        }
    };

    static final class Item {
        final byte[] data;
        final String name;
        final String mime;
        final int w, h;
        final Bitmap thumb;

        Item(byte[] d, String n, String m, int w, int h, Bitmap t) {
            data = d;
            name = n;
            mime = m;
            this.w = w;
            this.h = h;
            thumb = t;
        }
    }

    // ================================================================ 生命周期

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        buildUi();
        edgeToEdge();
        tabs.setSelectedQuiet(0);
        refreshAll();
        // 进程重启后没有任何引用，缓存里剩下的都算垃圾
        trimCache(0, 0);
    }

    @Override
    protected void onStop() {
        super.onStop();
        // 用户按返回/划掉任务：onDestroy 不一定被调用，这里也清一遍
        if (isFinishing()) {
            File keepA = outFile, keepB = videoFile;
            outFile = null;
            videoFile = null;
            trimCache(0, 0, keepA, keepB);
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        worker.shutdownNow();
        File keepA = outFile, keepB = videoFile;
        outFile = null;
        videoFile = null;
        trimCache(0, 0, keepA, keepB);
    }

    /** 内存吃紧时主动让出，别让系统来杀 */
    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level >= TRIM_MEMORY_RUNNING_LOW) {
            clearSrcCache();
        }
        if (level == TRIM_MEMORY_UI_HIDDEN || level >= TRIM_MEMORY_COMPLETE) {
            // 用户已经离开界面：除了当前仍在显示的那份，其余结果文件都清掉
            trimCache(1, 10 * 60 * 1000L, outFile, videoFile);
        }
    }

    /**
     * 清理缓存目录里的结果文件。
     * 只删「超出保留数量」且「已经放了足够久」的文件，避免删掉正在分享/预览的那份。
     */
    private void trimCache(int keepCount, long minAgeMs, File... protect) {
        File dir = CacheProvider.dir(this);
        File[] fs = dir.listFiles();
        if (fs == null || fs.length == 0) return;
        java.util.Arrays.sort(fs, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
        long now = System.currentTimeMillis();
        for (int i = 0; i < fs.length; i++) {
            File f = fs[i];
            if (!f.isFile()) continue;
            boolean kept = false;
            for (File p : protect) if (p != null && p.equals(f)) kept = true;
            if (kept || i < keepCount) continue;
            if (now - f.lastModified() < minAgeMs) continue;
            //noinspection ResultOfMethodCallIgnored
            f.delete();
        }
    }

    // ================================================================ 界面

    private void buildUi() {
        root = new FrameLayout(this);
        root.setBackgroundResource(R.drawable.bg_window);
        root.addView(new Aurora(this), new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        root.addView(scroll, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        content = Kit.col(this);
        content.setPadding(Kit.dp(this, 20), 0, Kit.dp(this, 20), Kit.dp(this, 30));
        scroll.addView(content, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        buildHeader();
        buildTabs();
        buildPanelA();
        buildPanelB();
        buildPanelC();
        buildResultCard();
        buildFooter();
        setContentView(root);
    }

    private void buildHeader() {
        TextView title = Kit.title(this, "掩影", 28, Kit.TEXT);
        title.setLetterSpacing(0.05f);
        content.addView(title, Kit.mpxTop(this, ViewGroup.LayoutParams.WRAP_CONTENT, 14));

        String ver = appVersion();
        TextView sub = Kit.text(this,
                "把画面打散 · 把文件藏起来" + (ver.isEmpty() ? "" : " · v" + ver),
                12.5f, Kit.TEXT2);
        sub.setLetterSpacing(0.03f);
        content.addView(sub, Kit.mpxTop(this, ViewGroup.LayoutParams.WRAP_CONTENT, 7));

        LinearLayout badges = Kit.row(this);
        String[] items = {"本地处理", "零权限", "不上传"};
        for (int i = 0; i < items.length; i++) {
            TextView b = Kit.text(this, items[i], 10.5f, Kit.TEXT2);
            b.setTypeface(Kit.medium());
            b.setLetterSpacing(0.05f);
            int ph = Kit.dp(this, 8), pv = Kit.dp(this, 4);
            b.setPadding(ph, pv, ph, pv);
            b.setBackground(Kit.stroke(this, 0x0CFFFFFF, 0x1AFFFFFF, 9));
            LinearLayout.LayoutParams lp = Kit.wrap();
            if (i > 0) lp.leftMargin = Kit.dp(this, 6);
            badges.addView(b, lp);
        }
        content.addView(badges, Kit.mpxTop(this, ViewGroup.LayoutParams.WRAP_CONTENT, 11));
    }

    /** 读取 APK 的 versionName（由 VERSION 文件经构建脚本写入） */
    private String appVersion() {
        try {
            String v = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
            return v == null ? "" : v;
        } catch (Exception e) {
            return "";
        }
    }

    private void buildTabs() {
        tabs = new Chips(this, new String[]{"像素混淆", "隐写藏图", "SBF2 加密"}, Chips.PILL);
        tabs.setOnPick(index -> {
            hideResult();
            refreshAll();
        });
        content.addView(tabs, Kit.mpxTop(this, ViewGroup.LayoutParams.WRAP_CONTENT, 20));
    }

    private LinearLayout makeCard(LinearLayout parent, float topMargin) {
        LinearLayout box = Kit.cardBox(this, 18);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = Kit.dp(this, topMargin);
        parent.addView(box, lp);
        return box;
    }

    private void addLabel(LinearLayout box, String text, float topDp) {
        TextView t = Kit.label(this, text);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = Kit.dp(this, topDp);
        box.addView(t, lp);
    }

    private void addFull(LinearLayout box, View v, float topDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = Kit.dp(this, topDp);
        box.addView(v, lp);
    }

    // ---------------------------------------------------------------- 面板 A

    private void buildPanelA() {
        panelA = Kit.col(this);
        content.addView(panelA, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout card1 = makeCard(panelA, 14);
        LinearLayout head = Kit.row(this);
        TextView l1 = Kit.label(this, "① 选择图片");
        head.addView(l1, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        reselBtn = Kit.title(this, "重新选择", 12f, Kit.ACCENT);
        reselBtn.setVisibility(View.GONE);
        reselBtn.setPadding(Kit.dp(this, 8), Kit.dp(this, 2), 0, Kit.dp(this, 2));
        reselBtn.setOnClickListener(v -> pickImages(REQ_SRC, true));
        head.addView(reselBtn);
        card1.addView(head);

        pvSrc = new Preview(this);
        pvSrc.setAutoHeight(true);
        pvSrc.setOnClickListener(v -> {
            if (srcUris.isEmpty()) pickImages(REQ_SRC, true);
            else openSourceViewer();
        });
        // 相册选择器偶尔会返回云端条目（本地没有文件），长按可改用文件浏览
        pvSrc.setOnLongClickListener(v -> {
            pickImageViaDocuments(REQ_SRC, true);
            return true;
        });
        // 左右滑动切换预览图
        pvSrc.setSwipeListener(dir -> {
            if (srcUris.size() > 1) showSource(srcIndex + dir, dir);
        });
        addFull(card1, pvSrc, 12);

        LinearLayout card2 = makeCard(panelA, 14);
        addLabel(card2, "混淆算法", 0);
        algoChips = new Chips(this, new String[]{"曲线混淆", "密钥混淆"}, Chips.CHIP);
        algoChips.setOnPick(index -> {
            if (index == 1) fmt.setSelected(1, false);   // 密钥混淆必须 PNG 无损
            hideResult();
            refreshAll();
        });
        addFull(card2, algoChips, 9);

        scKeyBlock = Kit.col(this);
        scKeyBlock.addView(Kit.label(this, "密钥"));
        LinearLayout scKeyBox = Kit.row(this);
        scKeyBox.setBackground(Kit.stroke(this, Kit.FIELD, Kit.STROKE, 16));
        scKeyBox.setPadding(Kit.dp(this, 15), 0, Kit.dp(this, 15), 0);
        scKey = new EditText(this);
        scKey.setBackground(null);
        scKey.setHint("留空使用默认密钥");
        scKey.setHintTextColor(Kit.TEXT3);
        scKey.setTextColor(Kit.TEXT);
        scKey.setTextSize(13.5f);
        scKey.setTypeface(Kit.regular());
        scKey.setInputType(InputType.TYPE_CLASS_TEXT);
        scKey.setSingleLine(true);
        scKey.setPadding(0, Kit.dp(this, 13), 0, Kit.dp(this, 13));
        scKeyBox.addView(scKey, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        LinearLayout.LayoutParams kb = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        kb.topMargin = Kit.dp(this, 9);
        scKeyBlock.addView(scKeyBox, kb);
        addFull(card2, scKeyBlock, 16);

        addLabel(card2, "输出格式", 16);
        fmt = new Chips(this, new String[]{"JPEG", "PNG"}, Chips.CHIP);
        fmt.setOnPick(index -> {
            if (algoChips.getSelected() == 1 && index != 1) {
                fmt.setSelected(1, false);
                snack("密钥混淆必须用 PNG 才能无损还原", true);
                return;
            }
            hideResult();
        });
        addFull(card2, fmt, 9);

        fmtNote = Kit.text(this,
                "JPEG 更能扛住微信/微博的二次压缩，PNG 无损可精确还原。",
                11.5f, Kit.TEXT3);
        fmtNote.setLineSpacing(Kit.dp(this, 3), 1f);
        addFull(card2, fmtNote, 12);

        // 两个按钮：混淆 / 解混淆
        LinearLayout row = Kit.row(this);
        actScramble = new ActionButton(this);
        actScramble.setLabel("混淆");
        actScramble.setListener(this::startScrambleBatch);
        actUnscramble = new ActionButton(this);
        actUnscramble.setLabel("解混淆");
        actUnscramble.setStyle(ActionButton.STYLE_SECONDARY);
        actUnscramble.setListener(() -> startUnscrambleBatch());
        actScramble.setDisabledListener(() -> onDisabledTap(actScramble));
        actUnscramble.setDisabledListener(() -> onDisabledTap(actUnscramble));

        LinearLayout.LayoutParams a = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        LinearLayout.LayoutParams b = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        b.leftMargin = Kit.dp(this, 10);
        row.addView(actScramble, a);
        row.addView(actUnscramble, b);
        panelA.addView(row, Kit.mpxTop(this, ViewGroup.LayoutParams.WRAP_CONTENT, 18));

        hintA = Kit.text(this, "", 11.5f, Kit.TEXT3);
        hintA.setLineSpacing(Kit.dp(this, 3), 1f);
        hintA.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hp.topMargin = Kit.dp(this, 14);
        panelA.addView(hintA, hp);

        albumTitle = Kit.title(this, "", 13f, Kit.TEXT2);
        albumTitle.setVisibility(View.GONE);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tp.topMargin = Kit.dp(this, 22);
        panelA.addView(albumTitle, tp);

        albumBox = Kit.col(this);
        panelA.addView(albumBox, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    // ---------------------------------------------------------------- 面板 B

    private void buildPanelB() {
        panelB = Kit.col(this);
        panelB.setVisibility(View.GONE);
        content.addView(panelB, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout card1 = makeCard(panelB, 14);
        dirB = new Chips(this, new String[]{"藏入", "取出"}, Chips.PILL);
        dirB.setOnPick(index -> {
            hideResult();
            refreshAll();
        });
        addFull(card1, dirB, 0);

        pvPayload = new Preview(this);
        pvPayload.setEmpty("点击选择要隐藏的文件", "任意类型 · 视频 / 文档 / 压缩包");
        pvPayload.setOnClickListener(v -> pickFile(REQ_PAYLOAD, "*/*"));
        addFull(card1, pvPayload, 14);

        pvStegoImg = new Preview(this);
        pvStegoImg.setEmpty("点击从相册选择加密后的图片", "长按可改用文件浏览 · 必须是 PNG 原图");
        pvStegoImg.setVisibility(View.GONE);
        pvStegoImg.setOnClickListener(v -> pickImages(REQ_STEGO_IMG, false));
        pvStegoImg.setOnLongClickListener(v -> {
            pickImageViaDocuments(REQ_STEGO_IMG, false);
            return true;
        });
        addFull(card1, pvStegoImg, 14);

        LinearLayout card2 = makeCard(panelB, 14);

        coverRow = Kit.row(this);
        coverRow.setBackground(Kit.stroke(this, Kit.FIELD, Kit.STROKE, 16));
        int cp = Kit.dp(this, 15);
        coverRow.setPadding(cp, cp, cp, cp);
        TextView ct = Kit.text(this, "封面图片", 13.5f, Kit.TEXT2);
        coverRow.addView(ct, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        coverValue = Kit.title(this, "默认封面", 13.5f, Kit.ACCENT);
        coverRow.addView(coverValue);
        coverRow.setClickable(true);
        pressable(coverRow);
        coverRow.setOnClickListener(v -> pickImages(REQ_COVER, false));
        addFull(card2, coverRow, 0);

        addLabel(card2, "密码（可选）", 16);
        LinearLayout pwBox = Kit.row(this);
        pwBox.setBackground(Kit.stroke(this, Kit.FIELD, Kit.STROKE, 16));
        pwBox.setPadding(Kit.dp(this, 15), 0, Kit.dp(this, 15), 0);
        pw = new EditText(this);
        pw.setBackground(null);
        pw.setHint("留空则不加密，仅隐藏");
        pw.setHintTextColor(Kit.TEXT3);
        pw.setTextColor(Kit.TEXT);
        pw.setTextSize(13.5f);
        pw.setTypeface(Kit.regular());
        pw.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        pw.setSingleLine(true);
        pw.setTransformationMethod(
                android.text.method.PasswordTransformationMethod.getInstance());
        pw.setPadding(0, Kit.dp(this, 13), 0, Kit.dp(this, 13));
        pwBox.addView(pw, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        addFull(card2, pwBox, 9);

        bitsBlock = Kit.col(this);
        bitsBlock.addView(Kit.label(this, "隐写深度"));
        bitsChips = new Chips(this, new String[]{"2 位", "6 位", "8 位"}, Chips.CHIP);
        bitsChips.setSelectedQuiet(1);
        bitsChips.setOnPick(index -> {
            hideResult();
            updateCapacityNote();
        });
        LinearLayout.LayoutParams bl2 = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bl2.topMargin = Kit.dp(this, 9);
        bitsBlock.addView(bitsChips, bl2);
        addFull(card2, bitsBlock, 16);

        capText = Kit.text(this, "", 11.5f, Kit.TEXT3);
        capText.setLineSpacing(Kit.dp(this, 3), 1f);
        addFull(card2, capText, 10);

        actStego = new ActionButton(this);
        actStego.setLabel("加密并隐藏");
        actStego.setListener(this::onStegoAction);
        actStego.setDisabledListener(() -> onDisabledTap(actStego));
        panelB.addView(actStego, Kit.mpxTop(this, ViewGroup.LayoutParams.WRAP_CONTENT, 18));

        hintB = Kit.text(this, "", 11.5f, Kit.TEXT3);
        hintB.setLineSpacing(Kit.dp(this, 3), 1f);
        hintB.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hp.topMargin = Kit.dp(this, 14);
        panelB.addView(hintB, hp);
    }

    // ---------------------------------------------------------------- 面板 C

    private void buildPanelC() {
        panelC = Kit.col(this);
        panelC.setVisibility(View.GONE);
        content.addView(panelC, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout card1 = makeCard(panelC, 14);
        addLabel(card1, "① 选择文件", 0);
        pvFile = new Preview(this);
        pvFile.setEmpty("点击选择文件", "任意格式 · 加密后的 .vovo 也能直接选");
        pvFile.setOnClickListener(v -> pickFile(REQ_FILE, "*/*"));
        addFull(card1, pvFile, 12);

        LinearLayout card2 = makeCard(panelC, 14);
        addLabel(card2, "密钥（可选）", 0);
        LinearLayout keyBox = Kit.row(this);
        keyBox.setBackground(Kit.stroke(this, Kit.FIELD, Kit.STROKE, 16));
        keyBox.setPadding(Kit.dp(this, 15), 0, Kit.dp(this, 15), 0);
        fileKey = new EditText(this);
        fileKey.setBackground(null);
        fileKey.setHint("留空：使用内置密钥 / 自动生成随机密钥");
        fileKey.setHintTextColor(Kit.TEXT3);
        fileKey.setTextColor(Kit.TEXT);
        fileKey.setTextSize(13.5f);
        fileKey.setTypeface(Kit.regular());
        fileKey.setInputType(InputType.TYPE_CLASS_TEXT);
        fileKey.setSingleLine(true);
        fileKey.setPadding(0, Kit.dp(this, 13), 0, Kit.dp(this, 13));
        keyBox.addView(fileKey, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        addFull(card2, keyBox, 9);

        addLabel(card2, "密钥处理", 16);
        embedChips = new Chips(this, new String[]{"写进文件", "不写进文件"}, Chips.CHIP);
        embedChips.setOnPick(index -> {
            hideResult();
            refreshAll();
        });
        addFull(card2, embedChips, 9);

        TextView note = Kit.text(this,
                "写进文件：密钥随 .vovo 一起保存，对方拿到即可打开（没填密钥时会自动生成随机密钥）。\n"
                        + "不写进文件：解密时必须输入相同密钥；密钥留空则使用内置密钥。",
                11.5f, Kit.TEXT3);
        note.setLineSpacing(Kit.dp(this, 3), 1f);
        addFull(card2, note, 12);

        actFile = new ActionButton(this);
        actFile.setLabel("加密并保存");
        actFile.setListener(this::onFileAction);
        actFile.setDisabledListener(() -> onDisabledTap(actFile));
        panelC.addView(actFile, Kit.mpxTop(this, ViewGroup.LayoutParams.WRAP_CONTENT, 18));

        hintC = Kit.text(this, "", 11.5f, Kit.TEXT3);
        hintC.setLineSpacing(Kit.dp(this, 3), 1f);
        hintC.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hp.topMargin = Kit.dp(this, 14);
        panelC.addView(hintC, hp);
    }

    private void buildResultCard() {
        resultCard = Kit.cardBox(this, 18);
        resultCard.setVisibility(View.GONE);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = Kit.dp(this, 14);
        content.addView(resultCard, lp);

        resultTitle = Kit.title(this, "完成", 16, Kit.TEXT);
        resultCard.addView(resultTitle);

        pvResult = new Preview(this);
        pvResult.setOnClickListener(v -> {
            if (videoFile != null) {
                new VideoDialog(MainActivity.this, videoFile).show();
            } else if (outBytes != null) {
                new ViewerDialog(MainActivity.this, bytesPager(outBytes, outName), 0,
                        sinkForCurrent(), bgLoader).show();
            }
        });
        addFull(resultCard, pvResult, 12);

        resultInfo = Kit.text(this, "", 12, Kit.TEXT2);
        resultInfo.setLineSpacing(Kit.dp(this, 3), 1f);
        addFull(resultCard, resultInfo, 12);

        LinearLayout row = Kit.row(this);
        TextView save = pill("保存到本机", true, v -> doSave());
        TextView share = pill("分享", false, v -> doShare());
        LinearLayout.LayoutParams a = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1.25f);
        LinearLayout.LayoutParams b = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        b.leftMargin = Kit.dp(this, 10);
        row.addView(save, a);
        row.addView(share, b);
        addFull(resultCard, row, 16);
    }

    private void buildFooter() {
        TextView foot = Kit.text(this,
                "四种玩法 · 曲线混淆 / 密钥混淆 / 隐写藏图 / SBF2 加密",
                10.5f, Kit.TEXT3);
        foot.setGravity(Gravity.CENTER);
        foot.setLineSpacing(Kit.dp(this, 3), 1f);
        LinearLayout.LayoutParams fp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        fp.topMargin = Kit.dp(this, 22);
        content.addView(foot, fp);
    }

    private TextView pill(String text, boolean primary, View.OnClickListener l) {
        TextView t = Kit.title(this, text, 14, primary ? Kit.DARK_TEXT : Kit.TEXT);
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, Kit.dp(this, 14), 0, Kit.dp(this, 14));
        t.setBackground(primary
                ? Kit.gradient(this, Kit.ACCENT_GRADIENT, 16)
                : Kit.stroke(this, Kit.FIELD, Kit.STROKE, 16));
        t.setClickable(true);
        pressable(t);
        t.setOnClickListener(l);
        return t;
    }

    private void pressable(View v) {
        v.setOnTouchListener((view, e) -> {
            if (!view.isClickable()) return false;
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    view.animate().alpha(0.6f).setDuration(70).start();
                    break;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    view.animate().alpha(1f).setDuration(140).start();
                    break;
            }
            return false;
        });
    }

    // ================================================================ 系统栏

    private void edgeToEdge() {
        getWindow().setStatusBarColor(0x00000000);
        getWindow().setNavigationBarColor(0x00000000);
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
        } else {
            getWindow().getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        }
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            int top = insets.getSystemWindowInsetTop();
            int bottom = insets.getSystemWindowInsetBottom();
            content.setPadding(Kit.dp(this, 20), top + Kit.dp(this, 8),
                    Kit.dp(this, 20), Kit.dp(this, 30) + bottom);
            return insets;
        });
    }

    // ================================================================ 状态刷新

    private void refreshAll() {
        final int tab = tabs.getSelected();
        final boolean tabA = tab == 0;
        final boolean tabB = tab == 1;
        final boolean tabC = tab == 2;
        final boolean hide = dirB.getSelected() == 0;
        final boolean busy = busyBtn != null;

        panelA.setVisibility(tabA ? View.VISIBLE : View.GONE);
        panelB.setVisibility(tabB ? View.VISIBLE : View.GONE);
        panelC.setVisibility(tabC ? View.VISIBLE : View.GONE);

        actScramble.setEnabled(!busy && !srcUris.isEmpty());
        actUnscramble.setEnabled(!busy && !srcUris.isEmpty());

        actStego.setLabel(hide ? "加密并隐藏" : "解密并提取");
        actStego.setEnabled(!busy && (hide ? payloadUri != null : stegoImageUri != null));

        actFile.setLabel(docDetecting ? "识别中…" : (docLocked ? "解密并还原" : "加密并保存"));
        actFile.setEnabled(!busy && docUri != null && !docPart && !docDetecting);

        pvPayload.setVisibility(hide ? View.VISIBLE : View.GONE);
        pvStegoImg.setVisibility(hide ? View.GONE : View.VISIBLE);
        coverRow.setVisibility(hide ? View.VISIBLE : View.GONE);
        bitsBlock.setVisibility(hide ? View.VISIBLE : View.GONE);
        capText.setVisibility(hide ? View.VISIBLE : View.GONE);
        reselBtn.setVisibility(srcUris.isEmpty() ? View.GONE : View.VISIBLE);

        if (tabA) {
            final boolean keyed = algoChips.getSelected() == 1;
            scKeyBlock.setVisibility(keyed ? View.VISIBLE : View.GONE);
            fmtNote.setText(keyed
                    ? "密钥混淆固定输出 PNG：像素异或后的密文像噪声，JPEG 压缩会毁掉数据、解出来全是糊的。"
                    : "JPEG 更能扛住微信/微博的二次压缩，PNG 无损可精确还原。");
            if (srcUris.isEmpty()) {
                pvSrc.setEmpty("点击选择图片", "可多选 · 长按改用文件浏览");
            }
            hintA.setText((srcUris.size() > 1
                    ? "已选 " + srcUris.size() + " 张：左右滑动上方预览可切换\n" : "")
                    + (keyed
                    ? "密钥混淆：按密钥打乱像素顺序并异或 RGB 通道，图片外观完全改变。\n"
                    + "解混淆：需要相同的密钥（留空 = 默认密钥）和完全相同的尺寸；固定 PNG 无损输出。"
                    : "曲线混淆：用 Hilbert 曲线把像素顺序打乱，纯置换、无密钥。\n"
                    + "解混淆：需要与混淆时完全相同的尺寸。可一次选多张批量处理。"));
        } else if (tabB) {
            hintB.setText(hide
                    ? "加密后的图看起来就是一张普通照片，文件藏在像素最低位里；\n务必以 PNG 原图形式发送，任何转码都会毁掉数据。"
                    : "无需手动选位深 —— 会自动从 1 位到 8 位逐一尝试。视频取出后可直接播放。");
            updateCapacityNote();
        } else {
            if (docUri == null) {
                hintC.setText("选择文件后自动判断该加密还是解密。\n"
                        + "SBF2 容器（AES-256-GCM）输出为 .vovo，和变电站页面 / APK 互通。");
            } else if (docPart) {
                hintC.setText("这是分卷文件（SBFV），暂不支持拆分卷恢复，请选择完整的 .vovo。");
            } else if (docLocked) {
                hintC.setText("检测到加密文件：用包内密钥会自动解开；\n"
                        + "否则请填入加密时的密钥，再点「解密并还原」。");
            } else {
                hintC.setText("检测到普通文件：点「加密并保存」生成 SBF2 容器（.vovo）。\n"
                        + "大文件按 4 MB 分块流式加密，不占内存。");
            }
        }
    }

    private void updateCapacityNote() {
        if (capText == null) return;
        final int bits = bitsValue();
        Bitmap cover = coverThumb;
        String where = cover != null
                ? "封面 " + cover.getWidth() + " × " + cover.getHeight()
                : defaultCoverDesc();
        // 封面不够大时会自动放大画布，所以真实上限取决于可用内存，而不是当前封面尺寸
        capText.setText(where + "，不够会自动放大画布；按 " + bits + " 位最多约可藏 "
                + Bitmaps.humanSize(maxPayloadByMemory(bits)));
    }

    private String defaultCoverDesc() {
        int[] d = Bitmaps.defaultCoverSize(this);
        return d[0] > 0 ? "默认封面 " + d[0] + " × " + d[1] : "默认封面";
    }

    /** 能安全处理的画布像素数：embed 期间 int[] 与 Bitmap 同时在，每像素约 12 字节 */
    private static long memoryBudgetPx() {
        return Runtime.getRuntime().maxMemory() * 55 / 100 / 12;
    }

    /**
     * 当前位深下、受内存限制的最大负载字节数。
     * 像素缓冲已经挪到直接内存，Java 堆里只剩：负载 + 容器副本（构建时同时存在）
     * 和最终的 PNG 字节（约 1.4 字节/像素）。
     */
    /**
     * 当前位深下能藏多大的文件。
     * 像素和容器都在原生内存里，Java 堆只放一份负载，所以瓶颈变成系统可用内存：
     * 峰值原生 ≈ (3.67 ~ 4.55) × 负载，这里按可用内存的一半并封顶 1.7 GB 估算。
     */
    private long maxPayloadByMemory(int bits) {
        // 全流式之后，内存不再随文件大小增长（只剩行缓冲），
        // 真正的约束来自格式与磁盘：
        //   1) PNG 的 IDAT 块长度是 int，单块最大 2 GB，留 15% 给 zlib 开销
        //   2) 画布边长超过 30000 时，手机的相册/看图工具基本打不开
        long byPng = 1700L << 20;
        double pxPerByte = 8.0 / (3.0 * bits);
        long bySide = (long) (30000.0 * 30000.0 / pxPerByte);
        return Math.min(Math.min(byPng, bySide), Stego.MAX_PAYLOAD);
    }

    /** 用一个 4×4 的小图探出 ARGB_8888 在原生内存里的 R/G/B 字节顺序 */
    private static int[] probeChannelOrder() {
        Bitmap t = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888);
        for (int y = 0; y < 4; y++) {
            for (int x = 0; x < 4; x++) {
                t.setPixel(x, y, 0xFF000000 | ((x * 60) << 16) | ((y * 60) << 8) | ((x + y) * 30));
            }
        }
        java.nio.ByteBuffer b = java.nio.ByteBuffer.allocateDirect(4 * 4 * 4);
        t.copyPixelsToBuffer(b);
        int[] off = probeChannelOffsets(t, b);
        t.recycle();
        return off;
    }

    private static final int[][] CHANNEL_PERMS = {
            {0, 1, 2}, {0, 2, 1}, {1, 0, 2}, {1, 2, 0}, {2, 0, 1}, {2, 1, 0}
    };

    /**
     * 直接内存里一个像素是 4 个字节，但 R/G/B 的先后顺序取决于平台。
     * 这里拿几个不透明像素和 getPixel() 的结果对照，推断出真实偏移。
     */
    private static int[] probeChannelOffsets(Bitmap b, java.nio.ByteBuffer buf) {
        int w = b.getWidth(), h = b.getHeight();
        int total = w * h;
        int[] samples = {0, 1, w / 2, (h / 2) * w + 1, total - 1};
        for (int[] perm : CHANNEL_PERMS) {
            boolean ok = true;
            int used = 0;
            for (int idx : samples) {
                if (idx < 0 || idx >= total) continue;
                int p = b.getPixel(idx % w, idx / w);
                if (((p >>> 24) & 0xFF) != 0xFF) continue;   // 半透明的会预乘，跳过
                used++;
                int base = idx * 4;
                if ((buf.get(base + perm[0]) & 0xFF) != ((p >>> 16) & 0xFF)
                        || (buf.get(base + perm[1]) & 0xFF) != ((p >>> 8) & 0xFF)
                        || (buf.get(base + perm[2]) & 0xFF) != (p & 0xFF)) {
                    ok = false;
                    break;
                }
            }
            if (ok && used > 0) return perm;
        }
        return new int[]{0, 1, 2};
    }

    private int bitsValue() {
        int i = bitsChips.getSelected();
        return Stego.BITS[Math.max(0, Math.min(Stego.BITS.length - 1, i))];
    }

    private String pwText() {
        return pw.getText().toString().trim();
    }

    // ================================================================ 选择器

    private void hideKeyboard() {
        try {
            InputMethodManager im = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            if (im == null) return;
            if (pw != null) im.hideSoftInputFromWindow(pw.getWindowToken(), 0);
            if (scKey != null) im.hideSoftInputFromWindow(scKey.getWindowToken(), 0);
            if (fileKey != null) im.hideSoftInputFromWindow(fileKey.getWindowToken(), 0);
        } catch (Exception ignored) {
        }
    }

    private void pickImages(int req, boolean multiple) {
        hideKeyboard();
        if (Build.VERSION.SDK_INT >= 33) {
            // Android 13+ 的系统相册选择器（Photo Picker）：不需要任何权限，直接进相册
            try {
                Intent i = new Intent(MediaStore.ACTION_PICK_IMAGES);
                i.setType("image/*");   // 必须设，否则相册里连视频也能选，选中就解不出来
                if (multiple) i.putExtra(MediaStore.EXTRA_PICK_IMAGES_MAX, 30);
                startActivityForResult(i, req);
                return;
            } catch (Throwable ignored) {
                // 设备没有相册选择器，回落到文件浏览
            }
        }
        pickImageViaDocuments(req, multiple);
    }

    private void pickImageViaDocuments(int req, boolean multiple) {
        hideKeyboard();
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("image/*");
        if (multiple) i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivityForResult(i, req);
    }

    private void pickFile(int req, String mime) {
        hideKeyboard();
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType(mime);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivityForResult(i, req);
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);

        if (req == REQ_SAVE) {
            if (res == RESULT_OK && data != null && data.getData() != null && outBytes != null) {
                try {
                    Streams.writeAll(this, data.getData(), outBytes);
                    snack("已保存到本机", false);
                } catch (Throwable t) {
                    snack("保存失败：" + msg(t), true);
                }
            }
            return;
        }
        if (res != RESULT_OK || data == null) return;

        switch (req) {
            case REQ_SRC: {
                ArrayList<Uri> picked = new ArrayList<>();
                int skipped = 0;
                ClipData cd = data.getClipData();
                if (cd != null) {
                    for (int i = 0; i < cd.getItemCount(); i++) {
                        Uri u = cd.getItemAt(i).getUri();
                        if (u == null) continue;
                        if (isImageUri(u)) picked.add(u);
                        else skipped++;
                    }
                } else if (data.getData() != null) {
                    if (isImageUri(data.getData())) picked.add(data.getData());
                    else skipped++;
                }
                if (picked.isEmpty()) {
                    if (skipped > 0) snack("选中的不是图片（可能是视频）", true);
                    return;
                }
                if (skipped > 0) snack("已跳过 " + skipped + " 个非图片文件", false);
                srcUris.clear();
                srcUris.addAll(picked);
                clearSrcCache();
                clearAlbum();
                loadSrcPreview();
                refreshAll();
                return;
            }
            case REQ_STEGO_IMG:
                if (data.getData() == null) return;
                stegoImageUri = data.getData();
                videoFile = null;
                hideResult();
                loadThumb(pvStegoImg, stegoImageUri, false);
                break;
            case REQ_PAYLOAD:
                if (data.getData() == null) return;
                payloadUri = data.getData();
                payloadName = Streams.displayName(this, payloadUri);
                payloadSize = Streams.size(this, payloadUri);
                pvPayload.setFile(payloadName,
                        payloadSize > 0 ? Bitmaps.humanSize(payloadSize) : "大小未知",
                        Streams.ext(payloadName).toUpperCase(Locale.US));
                verifyPayloadReadable();
                break;
            case REQ_COVER:
                if (data.getData() == null) return;
                coverUri = data.getData();
                coverValue.setText(Streams.displayName(this, coverUri));
                loadThumb(null, coverUri, true);
                break;
            case REQ_FILE:
                if (data.getData() == null) return;
                docUri = data.getData();
                docName = Streams.displayName(this, docUri);
                docSize = Streams.size(this, docUri);
                if (docSize < 0) docSize = Streams.declaredSize(this, docUri);
                docLocked = false;
                docPart = false;
                docDetecting = true;
                hideResult();
                updateDocPreview();
                detectDocAsync(docUri);
                break;
        }
        refreshAll();
    }

    private boolean isImageUri(Uri u) {
        try {
            String mime = getContentResolver().getType(u);
            return mime == null || mime.startsWith("image/");
        } catch (Throwable t) {
            return true;   // 判断不了就放行，交给后面解码时报错
        }
    }

    /**
     * 选完文件立刻验一下系统是不是真把数据交出来了。
     * 相册/文件选择器在内存紧张时会被系统回收，返回一个打不开的授权，
     * 早发现就能当场提示重选，而不是等点「加密并隐藏」才失败。
     */
    private void verifyPayloadReadable() {
        final Uri uri = payloadUri;
        if (uri == null) return;
        worker.execute(() -> {
            boolean ok = false;
            java.io.InputStream in = null;
            try {
                in = getContentResolver().openInputStream(uri);
                if (in != null) ok = in.read() >= 0;
            } catch (Throwable ignored) {
            } finally {
                if (in != null) try {
                    in.close();
                } catch (Exception ignored) {
                }
            }
            if (!ok) {
                ui.post(() -> {
                    payloadUri = null;
                    payloadSize = 0;
                    pvPayload.setEmpty("点击选择要隐藏的文件", "任意类型 · 视频 / 文档 / 压缩包");
                    snack("系统没把这个文件交出来（多为内存紧张时选择器被回收），请重新选一次", true);
                });
            }
        });
    }

    private void loadThumb(final Preview target, final Uri uri, final boolean isCover) {
        worker.execute(() -> {
            try {
                // 预览走流式抽取：几百 MB 的 PNG 也只用几 MB 内存
                final Bitmap b = Bitmaps.thumbFromPng(MainActivity.this, uri, 900);
                final int[] real = Bitmaps.pngSize(MainActivity.this, uri);
                final String dims = real != null
                        ? (real[0] + " × " + real[1])
                        : (b.getWidth() + " × " + b.getHeight());
                ui.post(() -> {
                    if (isCover) {
                        if (coverThumb != null && coverThumb != b && !coverThumb.isRecycled()) {
                            coverThumb.recycle();
                        }
                        coverThumb = b;
                    } else if (target != null) {
                        target.setBitmap(b, dims);
                    }
                    updateCapacityNote();
                });
            } catch (final Throwable t) {
                ui.post(() -> snack("无法读取图片：" + msg(t), true));
            }
        });
    }

    private void loadSrcPreview() {
        showSource(0, 0, 0);
    }

    /** 显示第 index 张源图；左右滑动预览时调用 */
    private void showSource(int index) {
        showSource(index, 0, 0);
    }

    /** @param swipeDir 非 0 表示这是滑动切换，用滑动动画；+1 下一张，-1 上一张 */
    private void showSource(int index, int swipeDir) {
        showSource(index, 0, swipeDir);
    }

    /**
     * @param attempt 本次切换已经跳过几张坏图，避免整列都坏时无限递归
     */
    private void showSource(int index, final int attempt, final int swipeDir) {
        if (srcUris.isEmpty()) {
            pvSrc.setEmpty("点击选择图片", "可多选 · 长按改用文件浏览");
            return;
        }
        final int n = srcUris.size();
        final int pos = ((index % n) + n) % n;
        srcIndex = pos;
        final int gen = ++srcGen;

        // 已在缓存里：同步换页，跟手吸附后不会二次跳变
        Bitmap cached = srcCache.get(pos);
        if (cached != null && !cached.isRecycled()) {
            applyPage(pos, cached, 0);
            prefetchNeighbors(pos);
            return;
        }

        final Uri uri = srcUris.get(pos);
        worker.execute(() -> {
            try {
                final Bitmap b = Bitmaps.decodeCapped(MainActivity.this, uri, 1_200_000L);
                ui.post(() -> {
                    if (gen != srcGen) {   // 又滑了，这次结果作废
                        if (b != null && !b.isRecycled()) b.recycle();
                        return;
                    }
                    cachePut(pos, b);
                    applyPage(pos, b, swipeDir);
                    prefetchNeighbors(pos);
                });
            } catch (final Throwable t) {
                android.util.Log.w("yanying", "showSource fail pos=" + pos + " : " + t);
                ui.post(() -> {
                    if (n > 1 && attempt + 1 < n) {
                        // 坏图直接跳过，别让用户觉得"滑了没反应"
                        snack("第 " + (pos + 1) + " 张读不出来，已跳过", true);
                        showSource(pos + 1, attempt + 1, swipeDir);
                    } else {
                        snack("这张图读不出来：可能已损坏或不是图片", true);
                    }
                });
            }
        });
    }

    /** 把第 pos 张设到预览上；swipeDir 非 0 表示邻居没准备好，用滑入动画兜底 */
    private void applyPage(int pos, Bitmap b, int swipeDir) {
        if (b == null || b.isRecycled()) return;
        int n = srcUris.size();
        String text = n > 1 ? (pos + 1) + " / " + n : (b.getWidth() + " × " + b.getHeight());
        if (swipeDir != 0) pvSrc.setBitmapAnimated(b, text, swipeDir);
        else pvSrc.setPage(b, text);
        updateNeighbors();
    }

    private void updateNeighbors() {
        if (pvSrc == null) return;
        pvSrc.setNeighbors(srcCache.get(srcIndex - 1), srcCache.get(srcIndex + 1));
    }

    /** 预解码左右相邻两张，手指拖起来时才有图可露 */
    private void prefetchNeighbors(final int pos) {
        final int n = srcUris.size();
        if (n <= 1) {
            updateNeighbors();
            return;
        }
        for (int off = -1; off <= 1; off += 2) {
            final int idx = pos + off;
            if (idx < 0 || idx >= n) continue;
            Bitmap have = srcCache.get(idx);
            if (have != null && !have.isRecycled()) continue;
            if (!prefetching.add(idx)) continue;
            final Uri uri = srcUris.get(idx);
            worker.execute(() -> {
                Bitmap b = null;
                try {
                    b = Bitmaps.decodeCapped(MainActivity.this, uri, 1_200_000L);
                } catch (Throwable ignored) {
                }
                final Bitmap bmp = b;
                ui.post(() -> {
                    prefetching.remove(idx);
                    if (bmp == null) return;
                    if (idx >= srcUris.size()) {
                        if (!bmp.isRecycled()) bmp.recycle();
                        return;
                    }
                    cachePut(idx, bmp);
                    if (Math.abs(idx - srcIndex) == 1) updateNeighbors();
                });
            });
        }
        updateNeighbors();
    }

    /** 只保留当前页和左右各一张，其余回收 */
    private void cachePut(int idx, Bitmap b) {
        Bitmap old = srcCache.put(idx, b);
        if (old != null && old != b && !old.isRecycled()) old.recycle();
        java.util.Iterator<java.util.Map.Entry<Integer, Bitmap>> it = srcCache.entrySet().iterator();
        while (it.hasNext()) {
            java.util.Map.Entry<Integer, Bitmap> e = it.next();
            if (Math.abs(e.getKey() - srcIndex) > 1) {
                it.remove();
                if (e.getValue() != b && !e.getValue().isRecycled()) e.getValue().recycle();
            }
        }
    }

    private void clearSrcCache() {
        srcCache.clear();
        prefetching.clear();
        if (pvSrc != null) pvSrc.setNeighbors(null, null);
    }

    // ================================================================ 混淆 / 解混淆（批量）

    private void startScrambleBatch() {
        startBatch(true);
    }

    private void startUnscrambleBatch() {
        startBatch(false);
    }

    private void startBatch(final boolean enc) {
        if (srcUris.isEmpty()) {
            snack("请先选择图片", false);
            return;
        }
        if (items.size() >= MAX_ITEMS) {
            snack("一次最多处理 " + MAX_ITEMS + " 张，先清空结果", true);
            return;
        }
        clearAlbum();
        hideKeyboard();
        setBusy(enc ? actScramble : actUnscramble);

        final ArrayList<Uri> uris = new ArrayList<>(srcUris);
        final boolean keyed = algoChips.getSelected() == 1;
        // 密钥混淆的密文接近噪声，JPEG 会破坏像素级异或；必须无损 PNG
        final boolean jpeg = !keyed && fmt.getSelected() == 0;
        final String key = scKey.getText().toString();
        final long maxPx = maxPixelsForScramble();
        final String tag = enc ? "混淆" : "解混淆";

        worker.execute(() -> {
            int done = 0;
            String lastErr = null;
            for (int i = 0; i < uris.size(); i++) {
                final int idx = i + 1;
                final int total = uris.size();
                ui.post(() -> progress((int) (100.0 * (idx - 1) / total), tag + " " + idx + "/" + total));
                try {
                    Bitmap src = Bitmaps.decodeCapped(MainActivity.this, uris.get(i), maxPx);
                    final int w = src.getWidth(), h = src.getHeight();
                    int[] px = new int[w * h];
                    src.getPixels(px, 0, w, 0, 0, w, h);
                    src.recycle();

                    int[] out = keyed
                            ? KeyedScramble.transform(px, w, h, enc, key)
                            : Hilbert.transform(px, w, h, enc);
                    px = null;   // 尽早释放源像素数组，降低峰值内存
                    Bitmap res = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                    res.setPixels(out, 0, w, 0, 0, w, h);
                    byte[] bytes = Bitmaps.encode(res, jpeg
                            ? Bitmap.CompressFormat.JPEG : Bitmap.CompressFormat.PNG, jpeg ? 95 : 100);
                    Bitmap thumb = Bitmaps.thumb(res, 640);
                    res.recycle();

                    final String name = (enc ? "cloaked_" : "restored_") + w + "x" + h
                            + "_" + System.currentTimeMillis() + (jpeg ? ".jpg" : ".png");
                    final String mime = jpeg ? "image/jpeg" : "image/png";
                    final Item it = new Item(bytes, name, mime, w, h, thumb);
                    ui.post(() -> {
                        items.add(it);
                        renderAlbum();
                    });
                    done++;
                } catch (OutOfMemoryError e) {
                    lastErr = "内存不足";
                } catch (Throwable t) {
                    lastErr = msg(t);
                }
            }
            final int ok = done;
            final String err = lastErr;
            ui.post(() -> {
                setBusy(null);
                refreshAll();
                if (ok == 0) {
                    snack("处理失败：" + (err == null ? "未知错误" : err), true);
                } else {
                    snack(ok + " 张完成" + (err == null ? "" : "，" + (uris.size() - ok) + " 张失败"), err != null);
                    scrollToAlbum();
                }
            });
        });
    }

    private long maxPixelsForScramble() {
        long max = Runtime.getRuntime().maxMemory();
        long cap = (long) (max * 0.42) / 16;
        return Math.max(1_000_000L, Math.min(8_000_000L, cap));
    }

    // ================================================================ 文件加密（.vovo / SBF2）

    private void updateDocPreview() {
        if (pvFile == null) return;
        if (docUri == null) {
            pvFile.setEmpty("点击选择文件", "任意格式 · 加密后的 .vovo 也能直接选");
            return;
        }
        String corner = docPart ? "分卷" : (docLocked ? "已加密" : "普通文件");
        pvFile.setFile(docName, docSize >= 0 ? Bitmaps.humanSize(docSize) : "大小未知", corner);
    }

    private void detectDocAsync(final Uri uri) {
        worker.execute(() -> {
            int kind = Sbf.DETECT_PLAIN;
            java.io.InputStream in = null;
            try {
                in = getContentResolver().openInputStream(uri);
                if (in != null) {
                    byte[] head = new byte[Sbf.PART_HEADER];
                    int n = 0;
                    while (n < head.length) {
                        int r = in.read(head, n, head.length - n);
                        if (r < 0) break;
                        if (r == 0) continue;
                        n += r;
                    }
                    kind = Sbf.detect(head, n);
                }
            } catch (Throwable ignored) {
            } finally {
                closeQuietly(in);
            }
            final int k = kind;
            ui.post(() -> {
                if (!uri.equals(docUri)) return;
                docLocked = k == Sbf.DETECT_SBF || k == Sbf.DETECT_VOVO;
                docPart = k == Sbf.DETECT_PART;
                docDetecting = false;
                updateDocPreview();
                refreshAll();
            });
        });
    }

    private void onFileAction() {
        if (busyBtn != null || docUri == null) return;
        hideKeyboard();
        startFileCrypt(!docLocked);
    }

    private void startFileCrypt(final boolean encrypt) {
        final Uri uri = docUri;
        final String name = docName;
        final long declared = docSize;
        final String pass = fileKey.getText().toString().trim();
        final boolean embed = embedChips.getSelected() == 0;
        hideResult();
        setBusy(actFile);
        progress(2, encrypt ? "准备加密" : "准备解密");

        worker.execute(() -> {
            java.io.InputStream in = null;
            java.io.OutputStream out = null;
            File tmpIn = null;
            File outF = null;
            try {
                long[] sizeBox = {declared};
                File[] tmpBox = {null};
                in = openDocInput(uri, sizeBox, tmpBox);
                tmpIn = tmpBox[0];
                final long size = sizeBox[0];
                if (size < 0) throw new Exception("无法读取文件大小");

                if (encrypt) {
                    outF = newCacheFile(name + ".vovo");
                    out = new java.io.BufferedOutputStream(new java.io.FileOutputStream(outF), 1 << 16);
                    final Sbf.Result r = Sbf.encrypt(in, size, name, pass, embed, true, out,
                            (done, total) -> progress(
                                    (int) Math.min(99, 4 + 93.0 * done / Math.max(1, total)), "加密中"));
                    closeQuietly(out);
                    out = null;
                    final long outLen = outF.length();
                    final String outName = name + ".vovo";
                    final String info = Bitmaps.humanSize(size) + " → " + Bitmaps.humanSize(outLen)
                            + " · AES-256-GCM · "
                            + (r.embeddedKey != null ? "密钥已写进文件"
                            : (r.effectiveKey != null ? "自定义密钥" : "内置密钥"));
                    final File fOut = outF;
                    outF = null;
                    ui.post(() -> {
                        setBusy(null);
                        refreshAll();
                        videoFile = null;
                        setOut(null, fOut, outName, "application/octet-stream");
                        pvResult.setFile(outName, Bitmaps.humanSize(outLen), "已加密");
                        resultTitle.setText("已加密");
                        resultInfo.setText(info);
                        revealResultCard();
                        snack("加密完成：" + outName, false);
                    });
                } else {
                    outF = newCacheFile("dec_" + System.currentTimeMillis() + ".bin");
                    out = new java.io.BufferedOutputStream(new java.io.FileOutputStream(outF), 1 << 16);
                    final Sbf.Result r = Sbf.decrypt(in, size, pass, out,
                            (done, total) -> progress(
                                    (int) Math.min(99, 4 + 93.0 * done / Math.max(1, total)), "解密中"));
                    closeQuietly(out);
                    out = null;
                    final String outName = sanitizeFileName(
                            r.name == null || r.name.isEmpty() ? "restored.bin" : r.name);
                    File target = newCacheFile(outName);
                    if (outF.renameTo(target)) {
                        outF = target;
                    }
                    final File fOut = outF;
                    outF = null;
                    final String ext = Streams.ext(outName);
                    final String mime = Streams.mimeOf(ext);
                    final boolean isVideo = isVideoExt(ext);
                    Bitmap vFrame = null;
                    long vDur = -1;
                    Bitmap thumb = null;
                    if (isVideo) {
                        progress(95, "准备视频");
                        vFrame = Bitmaps.videoFrame(fOut, 900);
                        vDur = Bitmaps.videoDuration(fOut);
                    } else if (mime.startsWith("image/")) {
                        progress(95, "生成预览");
                        thumb = imagePreview(fOut, ext);
                    }
                    final Bitmap fFrame = vFrame;
                    final Bitmap fThumb = thumb;
                    final long fDur = vDur;
                    final String info = Bitmaps.humanSize(r.size) + " · "
                            + (r.embeddedKey != null ? "使用包内密钥"
                            : (r.effectiveKey != null ? "自定义密钥" : "内置密钥"));
                    ui.post(() -> {
                        setBusy(null);
                        refreshAll();
                        setOut(null, fOut, outName, mime);
                        videoFile = isVideo ? fOut : null;
                        if (isVideo && fFrame != null) {
                            String dur = fDur > 0
                                    ? String.format(Locale.US, "%d:%02d", fDur / 60000, (fDur / 1000) % 60)
                                    : "视频";
                            pvResult.setBitmap(fFrame, "▶ " + dur);
                            resultTitle.setText("已解密（视频）");
                            resultInfo.setText(outName + "\n" + info + " · 点击封面播放");
                        } else if (isVideo) {
                            pvResult.setFile(outName, Bitmaps.humanSize(r.size), "已解密");
                            resultTitle.setText("已解密（视频）");
                            resultInfo.setText(outName + "\n" + info + " · 点击封面播放");
                        } else if (fThumb != null) {
                            pvResult.setBitmap(fThumb, "已解密");
                            resultTitle.setText("已解密");
                            resultInfo.setText(outName + "\n" + info);
                        } else {
                            pvResult.setFile(outName, Bitmaps.humanSize(r.size), "已解密");
                            resultTitle.setText("已解密");
                            resultInfo.setText(outName + "\n" + info);
                        }
                        revealResultCard();
                        snack("解密完成：" + outName, false);
                    });
                }
            } catch (final Throwable t) {
                if (out != null) closeQuietly(out);
                if (outF != null) {
                    //noinspection ResultOfMethodCallIgnored
                    outF.delete();
                }
                android.util.Log.w("yanying", "file crypt fail", t);
                fail(t);
            } finally {
                closeQuietly(in);
                if (tmpIn != null) {
                    //noinspection ResultOfMethodCallIgnored
                    tmpIn.delete();
                }
            }
        });
    }

    /** 生成解密后文件的预览缩略图；失败返回 null，不影响结果保存 */
    private Bitmap imagePreview(File f, String ext) {
        try {
            Uri u = CacheProvider.uriFor(f);
            if ("png".equalsIgnoreCase(ext)) {
                Bitmap b = Bitmaps.thumbFromPng(this, u, 900);
                if (b != null) return b;
            }
            Bitmap full = Bitmaps.decodeCapped(this, u, 2_000_000L);
            if (full == null) return null;
            Bitmap t = Bitmaps.thumb(full, 900);
            if (t != full) full.recycle();
            return t;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 打开选中文件；大小未知时先流式落到缓存临时文件再量长度 */
    private java.io.InputStream openDocInput(Uri uri, long[] sizeBox, File[] tmpBox) throws Exception {
        if (sizeBox[0] >= 0) {
            java.io.InputStream in = getContentResolver().openInputStream(uri);
            if (in == null) throw new java.io.FileNotFoundException("无法打开文件");
            return in;
        }
        File tmp = new File(CacheProvider.dir(this), "in_" + System.currentTimeMillis() + ".tmp");
        java.io.InputStream in = getContentResolver().openInputStream(uri);
        if (in == null) throw new java.io.FileNotFoundException("无法打开文件");
        try {
            java.io.OutputStream os = new java.io.BufferedOutputStream(
                    new java.io.FileOutputStream(tmp), 1 << 16);
            try {
                byte[] buf = new byte[1 << 16];
                long total = 0;
                int zeroRun = 0;
                while (true) {
                    int n = in.read(buf);
                    if (n < 0) break;
                    if (n == 0) {
                        if (++zeroRun > 8) break;
                        continue;
                    }
                    zeroRun = 0;
                    os.write(buf, 0, n);
                    total += n;
                }
                sizeBox[0] = total;
            } finally {
                closeQuietly(os);
            }
        } finally {
            closeQuietly(in);
        }
        tmpBox[0] = tmp;
        return new java.io.FileInputStream(tmp);
    }

    private File newCacheFile(String desired) {
        File dir = CacheProvider.dir(this);
        String base = sanitizeFileName(desired);
        File f = new File(dir, base);
        if (!f.exists()) return f;
        int dot = base.lastIndexOf('.');
        String stem = dot > 0 ? base.substring(0, dot) : base;
        String ext = dot > 0 ? base.substring(dot) : "";
        for (int i = 1; i < 10000; i++) {
            f = new File(dir, stem + "_" + i + ext);
            if (!f.exists()) return f;
        }
        return new File(dir, "file_" + System.currentTimeMillis());
    }

    private static String sanitizeFileName(String name) {
        String s = name == null ? "" : name;
        s = s.replaceAll("[\\\\/:*?\"<>|]", "_");
        int i = 0;
        while (i < s.length() && s.charAt(i) == '.') i++;
        s = s.substring(i);
        if (s.length() > 120) s = s.substring(0, 120);
        if (s.isEmpty()) s = "restored.bin";
        return s;
    }

    // ---------------------------------------------------------------- 相册

    private void clearAlbum() {
        items.clear();
        albumBox.removeAllViews();
        albumTitle.setVisibility(View.GONE);
    }

    private void renderAlbum() {
        albumBox.removeAllViews();
        if (items.isEmpty()) {
            albumTitle.setVisibility(View.GONE);
            return;
        }
        albumTitle.setVisibility(View.VISIBLE);
        albumTitle.setText("结果 · " + items.size() + " 张   点击任意一张查看大图");

        final int perRow = 3;
        for (int i = 0; i < items.size(); i += perRow) {
            LinearLayout row = Kit.row(this);
            int end = Math.min(i + perRow, items.size());
            for (int j = i; j < end; j++) {
                final Item it = items.get(j);
                AlbumCell cell = new AlbumCell(this);
                cell.setBitmap(it.thumb);
                cell.setCaption(it.w + "×" + it.h);
                cell.setOnClickListener(v -> openItem(it));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                if (j > i) lp.leftMargin = Kit.dp(this, 8);
                row.addView(cell, lp);
            }
            for (int k = end; k < i + perRow; k++) {
                View sp = new View(this);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, 1, 1f);
                if (k > i) lp.leftMargin = Kit.dp(this, 8);
                row.addView(sp, lp);
            }
            LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rp.topMargin = Kit.dp(this, 8);
            albumBox.addView(row, rp);
        }
    }

    private void openItem(Item it) {
        int idx = items.indexOf(it);
        if (idx < 0) idx = 0;
        new ViewerDialog(this, albumPager(), idx, albumSink(), bgLoader).show();
    }

    private void openSourceViewer() {
        if (srcUris.isEmpty()) return;
        new ViewerDialog(this, sourcePager(), srcIndex, null, bgLoader).show();
    }

    // ---------------------------------------------------------------- 查看器分页

    private final ViewerDialog.Loader bgLoader = new ViewerDialog.Loader() {
        @Override
        public void execute(Runnable r) {
            worker.execute(r);
        }
    };

    /** 选中的源图：左右滑动可逐张看 */
    private ViewerDialog.Pager sourcePager() {
        return new ViewerDialog.Pager() {
            @Override
            public int count() {
                return srcUris.size();
            }

            @Override
            public String caption(int i) {
                int n = srcUris.size();
                return n > 1 ? (i + 1) + " / " + n + "  ·  左右滑动切换" : "";
            }

            @Override
            public Bitmap load(int i) {
                try {
                    return Bitmaps.decodeCapped(MainActivity.this, srcUris.get(i), 6_000_000L);
                } catch (Throwable t) {
                    return null;
                }
            }
        };
    }

    /** 批量结果：左右滑动逐张看 */
    private ViewerDialog.Pager albumPager() {
        return new ViewerDialog.Pager() {
            @Override
            public int count() {
                return items.size();
            }

            @Override
            public String caption(int i) {
                Item it = items.get(i);
                return (i + 1) + " / " + items.size() + "  ·  " + it.w + " × " + it.h
                        + "  ·  " + Bitmaps.humanSize(it.data.length) + "  ·  左右滑动切换";
            }

            @Override
            public Bitmap load(int i) {
                return Bitmaps.decodeBytes(items.get(i).data, 6_000_000L);
            }
        };
    }

    private ViewerDialog.Pager bytesPager(final byte[] data, final String name) {
        return new ViewerDialog.Pager() {
            @Override
            public int count() {
                return 1;
            }

            @Override
            public String caption(int i) {
                return name + "  ·  " + Bitmaps.humanSize(data.length);
            }

            @Override
            public Bitmap load(int i) {
                return Bitmaps.decodeBytes(data, 6_000_000L);
            }
        };
    }

    private ViewerDialog.Sink albumSink() {
        return new ViewerDialog.Sink() {
            @Override
            public void onSave(int i) {
                if (i < 0 || i >= items.size()) return;
                Item it = items.get(i);
                setOut(it.data, null, it.name, it.mime);
                doSave();
            }

            @Override
            public void onShare(int i) {
                if (i < 0 || i >= items.size()) return;
                Item it = items.get(i);
                setOut(it.data, null, it.name, it.mime);
                doShare();
            }
        };
    }

    private ViewerDialog.Sink sinkForCurrent() {
        return new ViewerDialog.Sink() {
            @Override
            public void onSave(int i) {
                doSave();
            }

            @Override
            public void onShare(int i) {
                doShare();
            }
        };
    }

    // ================================================================ 隐写

    private void onStegoAction() {
        if (busyBtn != null) return;
        hideKeyboard();
        if (dirB.getSelected() == 0) startHide();
        else startReveal();
    }

    private void setBusy(ActionButton btn) {
        busyBtn = btn;
        // 大文件要跑好几分钟，别让屏幕自己锁上把任务打断
        android.view.Window w = getWindow();
        if (w != null) {
            if (btn != null) {
                w.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            } else {
                w.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            }
        }
        if (btn != null) {
            btn.setProgress(0);
            lastProgressAt = System.currentTimeMillis();
            ui.removeCallbacks(watchdog);
            ui.postDelayed(watchdog, 5_000);
        } else {
            ui.removeCallbacks(watchdog);
            // 关键：必须把 progress 归位，否则按钮会一直画着上一次的百分比
            actScramble.setProgress(-1);
            actUnscramble.setProgress(-1);
            actStego.setProgress(-1);
            actFile.setProgress(-1);
            actScramble.setLabel("混淆");
            actUnscramble.setLabel("解混淆");
        }
        refreshAll();
    }

    private void progress(final int p, final String label) {
        ui.post(() -> {
            if (busyBtn == null) return;
            lastProgressAt = System.currentTimeMillis();
            busyBtn.setLabel(label);
            busyBtn.setProgress(p);
        });
    }

    /** 按钮处于禁用态时点它，给个明确说法，而不是毫无反应 */
    private void onDisabledTap(ActionButton which) {
        if (busyBtn != null) {
            snack("正在处理中，请稍候…", false);
            return;
        }
        if (which == actStego) {
            snack(dirB.getSelected() == 0 ? "请先选择要隐藏的文件" : "请先选择加密后的图片", false);
        } else if (which == actFile) {
            snack(docUri == null ? "请先点击上方选择文件"
                    : (docDetecting ? "正在识别文件，请稍候…"
                    : "分卷文件暂不支持，请选择完整的 .vovo"), false);
        } else {
            snack("请先点击上方「选择图片」", false);
        }
    }

    private void fail(final Throwable t) {
        android.util.Log.w("yanying", "操作失败: " + msg(t), t);
        ui.post(() -> {
            setBusy(null);
            refreshAll();
            snack(msg(t), true);
        });
    }

    private static String msg(Throwable t) {
        String m = t.getMessage();
        if (m == null || m.isEmpty()) m = t.getClass().getSimpleName();
        return m;
    }

    // ================================================================ 全流式取出

    /** 判断能不能走流式路径；能就自己接管任务并返回 true */
    private boolean revealStream(final String password) {
        com.yanying.cloak.io.PngReader.Info info;
        java.io.InputStream in = null;
        try {
            in = getContentResolver().openInputStream(stegoImageUri);
            if (in == null) return false;
            info = com.yanying.cloak.io.PngReader.readInfo(in);
        } catch (Throwable t) {
            return false;                       // 不是 PNG / 读不了 → 交给老路径
        } finally {
            closeQuietly(in);
        }
        if (info == null || !info.supported) return false;
        final com.yanying.cloak.io.PngReader.Info fInfo = info;
        worker.execute(() -> {
            try {
                doRevealStream(fInfo, password);
            } catch (final Throwable t) {
                fail(t);
            }
        });
        return true;
    }

    private void doRevealStream(final com.yanying.cloak.io.PngReader.Info info,
                                final String password) throws Exception {
        final int w = info.width, h = info.height, ch = info.channels;

        // ---- 1. 只解前 64 行，用来定位位深 ----
        progress(18, "定位数据");
        final int bandRows = Math.min(h, 64);
        final byte[] band = new byte[bandRows * w * ch];
        final int[] gotRows = {0};
        java.io.InputStream in1 = getContentResolver().openInputStream(stegoImageUri);
        try {
            com.yanying.cloak.io.PngReader.decode(in1, info, (y, row, off, c) -> {
                if (y >= bandRows) return false;
                System.arraycopy(row, off, band, y * w * ch, w * ch);
                gotRows[0] = y + 1;
                return true;
            });
        } finally {
            closeQuietly(in1);
        }

        // PNG 里字节顺序固定是 R,G,B,A —— 不需要探测平台顺序
        final java.io.OutputStream nullOut = new java.io.OutputStream() {
            @Override
            public void write(int b) {
            }
        };

        int foundBits = -1;
        com.yanying.cloak.core.StegoPipe.Header foundHdr = null;
        String pwdFail = null;
        for (int b = 1; b <= 8 && foundBits < 0; b++) {
            com.yanying.cloak.core.StegoPipe.Reader r =
                    new com.yanying.cloak.core.StegoPipe.Reader(w, h, b, 0, 1, 2, password, nullOut);
            for (int y = 0; y < gotRows[0] && !r.finished(); y++) {
                r.feedRow(y, band, y * w * ch, ch);
            }
            if (r.header() != null) {
                foundBits = b;
                foundHdr = r.header();
            } else if (pwdFail == null && r.fail() != null
                    && (r.fail().contains("密码"))) {
                pwdFail = r.fail();
            }
        }
        if (foundBits < 0 || foundHdr == null) {
            throw new com.yanying.cloak.core.Stego.StegoException(
                    pwdFail != null ? pwdFail : "没有找到隐藏数据");
        }

        final int bits = foundBits;
        final boolean fenc = foundHdr.enc;
        final String fext = foundHdr.ext;
        final long fsize = foundHdr.payloadLen;
        progress(45, "解出文件");

        // ---- 2. 全量解码，边解边写盘 ----
        final String fname = "yanying_" + System.currentTimeMillis() + "." + fext;
        final File target = new File(CacheProvider.dir(this), fname);
        java.io.OutputStream os = new java.io.BufferedOutputStream(
                new java.io.FileOutputStream(target), 1 << 16);
        final com.yanying.cloak.core.StegoPipe.Reader reader =
                new com.yanying.cloak.core.StegoPipe.Reader(w, h, bits, 0, 1, 2, password, os);
        final int[] rowsDone = {0};
        final long decStart = System.currentTimeMillis();
        boolean ok = false;
        try {
            java.io.InputStream in2 = getContentResolver().openInputStream(stegoImageUri);
            try {
                com.yanying.cloak.io.PngReader.decode(in2, info, (y, row, off, c) -> {
                    if (rowsDone[0]++ % 100 == 0) {
                        tick(45 + (int) (35L * y / Math.max(1, h)), "解出文件",
                                decStart, y, h, fsize);
                    }
                    return reader.feedRow(y, row, off, c) && !reader.finished();
                });
            } finally {
                closeQuietly(in2);
            }
            ok = true;
        } finally {
            try {
                os.flush();
                os.close();
            } catch (Exception ignored) {
            }
            if (!ok) {
                //noinspection ResultOfMethodCallIgnored
                target.delete();
            }
        }
        if (!reader.finished() || reader.payloadWritten() != fsize) {
            //noinspection ResultOfMethodCallIgnored
            target.delete();
            throw new com.yanying.cloak.core.Stego.StegoException("数据不完整，可能图片被改动过");
        }

        // ---- 3. .binpng 拆壳（内层是一张 PNG，RGB 连起来就是原文件）----
        File realTarget = target;
        String realExt = fext;
        if (fext.endsWith(".binpng")) {
            progress(88, "还原视频");
            String inner = fext.substring(0, fext.length() - ".binpng".length());
            File out2 = new File(CacheProvider.dir(this),
                    "yanying_" + System.currentTimeMillis() + "." + inner);
            long n = unwrapBinPngToFile(target, out2);
            if (n <= 0) {
                //noinspection ResultOfMethodCallIgnored
                out2.delete();
                throw new com.yanying.cloak.core.Stego.StegoException("视频包装无法还原");
            }
            //noinspection ResultOfMethodCallIgnored
            target.delete();
            realTarget = out2;
            realExt = inner;
        }

        // ---- 4. 出结果卡 ----
        final String mime = Streams.mimeOf(realExt);
        final boolean isVideo = isVideoExt(realExt);
        final long realSize = realTarget.length();
        final String rfname = "yanying_" + System.currentTimeMillis() + "." + realExt;
        final File fOut = realTarget;
        final String fExt = realExt;
        Bitmap vFrame = null;
        long vDur = -1;
        Bitmap thumb = null;
        if (isVideo) {
            progress(88, "准备视频");
            vFrame = Bitmaps.videoFrame(realTarget, 900);
            vDur = Bitmaps.videoDuration(realTarget);
        } else if (mime.startsWith("image/")) {
            thumb = Bitmaps.thumbFromPng(this, CacheProvider.uriFor(realTarget), 900);
        }
        final Bitmap fFrame = vFrame;
        final Bitmap fThumb = thumb;
        final long fDur = vDur;
        final int fw = w, fh = h;
        ui.post(() -> {
            setBusy(null);
            refreshAll();
            setOut(null, fOut, rfname, mime);
            videoFile = isVideo ? fOut : null;
            if (isVideo && fFrame != null) {
                String dur = fDur > 0
                        ? String.format(Locale.US, "%d:%02d", fDur / 60000, (fDur / 1000) % 60)
                        : "视频";
                pvResult.setBitmap(fFrame, "▶ " + dur);
                resultTitle.setText("已经取出（视频）");
            } else if (fThumb != null) {
                pvResult.setBitmap(fThumb, fw + " × " + fh);
                resultTitle.setText("已经取出");
            } else {
                resultTitle.setText("已经取出");
            }
            resultInfo.setText(fw + " × " + fh + "  ·  " + fExt.toUpperCase(Locale.US)
                    + "  ·  " + Bitmaps.humanSize(realSize) + "  ·  " + bits + " 位"
                    + (fenc ? "  ·  已解密" : "  ·  未加密"));
            revealResultCard();
            snack("取出完成：" + rfname, false);
        });
    }

    private static void closeQuietly(java.io.Closeable c) {
        if (c != null) {
            try {
                c.close();
            } catch (Exception ignored) {
            }
        }
    }
    private void startHide() {
        if (payloadUri == null) {
            snack("请先选择要隐藏的文件", false);
            return;
        }
        setBusy(actStego);
        progress(5, "打包中");
        final String password = pwText();
        final int bits = bitsValue();
        final String ext = Streams.ext(payloadName);

        worker.execute(() -> {
            try {
                // 优先走全流式：逐行生成像素直接压缩，不建整块画布
                if (doHideStream(password, bits, ext)) return;
                long limitBytes = maxPayloadByMemory(bits);
                long declared = Streams.size(MainActivity.this, payloadUri);
                final long payloadLen;
                java.nio.ByteBuffer container;
                if (declared > 0) {
                    if (declared > limitBytes) {
                        throw new Exception("文件太大：按 " + bits + " 位最多约 "
                                + Bitmaps.humanSize(limitBytes) + "，可以试试更高的位深");
                    }
                    boolean enc = password != null && !password.isEmpty();
                    container = Stego.allocContainer((int) declared, ext, enc);
                    long got = Streams.copyInto(MainActivity.this, payloadUri, container,
                            Stego.payloadOffset(ext, enc));
                    if (got != declared) {
                        throw new Exception("读取不完整（" + got + " / " + declared + " 字节），请重试");
                    }
                    Stego.seal(container, (int) declared, ext, password);
                    payloadLen = declared;
                } else {
                    byte[] payload = Streams.readAll(MainActivity.this, payloadUri);
                    if (payload.length == 0) throw new Exception("文件是空的");
                    if (payload.length > limitBytes) {
                        throw new Exception("文件太大：按 " + bits + " 位最多约 "
                                + Bitmaps.humanSize(limitBytes) + "，可以试试更高的位深");
                    }
                    payloadLen = payload.length;
                    container = Stego.buildNative(payload, ext, password);
                }
                progress(22, "加密中");

                final long containerLen = container.capacity();
                Bitmap cover;
                if (coverUri != null) {
                    cover = Bitmaps.decodeFull(MainActivity.this, coverUri);
                } else {
                    cover = Bitmaps.defaultCover(MainActivity.this);
                    if (cover == null) throw new Exception("默认封面读取失败");
                }

                // 算目标画布尺寸，但**不**生成放大的 Bitmap：
                // 256 MB 在 8 位下画布约 9460²，一张 Bitmap 就是 350 MB，
                // 加上同样大的像素缓冲，等于平白多占一倍内存。
                long cap = Stego.maxPayload(cover.getWidth(), cover.getHeight(), bits);
                int w0, h0;
                if (cap < containerLen) {
                    double f = Math.sqrt((containerLen + 64.0) / Math.max(1.0, cap));
                    w0 = (int) Math.ceil(cover.getWidth() * f);
                    h0 = (int) Math.ceil(cover.getHeight() * f);
                    // 按 f² 估算会有取整误差（保留区是 floor 取整），必须实测确认装得下，
                    // 否则容器尾部会被截断，取出时报「有效载荷损坏」
                    int guard = 0;
                    while (Stego.maxPayload(w0, h0, bits) < containerLen && guard++ < 60) {
                        w0 = (int) Math.ceil(w0 * 1.02) + 1;
                        h0 = (int) Math.ceil(h0 * 1.02) + 1;
                    }
                } else {
                    w0 = cover.getWidth();
                    h0 = cover.getHeight();
                }
                final int w = w0, h = h0;


                progress(45, "写入像素");

                // 平台通道顺序用一个 4×4 的小图探出来，然后直接把封面重采样进像素缓冲
                final int[] ch = probeChannelOrder();
                final int alphaOff = 6 - ch[0] - ch[1] - ch[2];

                final int cw = cover.getWidth(), chh = cover.getHeight();
                int[] src = new int[cw * chh];
                cover.getPixels(src, 0, cw, 0, 0, cw, chh);
                cover.recycle();

                java.nio.ByteBuffer px = java.nio.ByteBuffer.allocateDirect(w * h * 4);
                for (int y = 0; y < h; y++) {
                    int sy = (int) ((long) y * chh / h);
                    int rowSrc = sy * cw;
                    int rowDst = y * w * 4;
                    for (int x = 0; x < w; x++) {
                        int p = src[rowSrc + (int) ((long) x * cw / w)];
                        int q = rowDst + x * 4;
                        px.put(q + ch[0], (byte) (p >>> 16));
                        px.put(q + ch[1], (byte) (p >>> 8));
                        px.put(q + ch[2], (byte) p);
                        px.put(q + alphaOff, (byte) 0xFF);
                    }
                }
                src = null;

                Stego.embedNative(container, px, w, h, bits, ch[0], ch[1], ch[2]);
                container = null;
                progress(82, "生成 PNG");

                // 边压缩边写文件：PNG 本身不进 Java 堆
                final String name = "yanying_" + System.currentTimeMillis() + ".png";
                File out = new File(CacheProvider.dir(MainActivity.this), name);
                Png.encodeToFile(px, w, h, ch[0], ch[1], ch[2], alphaOff, out);
                final Bitmap preview = Png.thumb(px, w, h, ch[0], ch[1], ch[2], alphaOff, 900);
                px = null;
                final long outSize = out.length();
                final String info = w + " × " + h + "  ·  " + Bitmaps.humanSize(outSize)
                        + "  ·  藏着 " + Bitmaps.humanSize(payloadLen)
                        + "  ·  " + bits + " bit" + (password.isEmpty() ? "  ·  未加密" : "  ·  已加密");

                ui.post(() -> {
                    setBusy(null);
                    refreshAll();
                    videoFile = null;
                    setOut(null, out, name, "image/png");
                    pvResult.setBitmap(preview, w + " × " + h);
                    resultTitle.setText("已经藏好");
                    resultInfo.setText(info);
                    revealResultCard();
                    snack("完成，记得用 PNG 原图发送", false);
                });
            } catch (OutOfMemoryError e) {
                android.util.Log.w("yanying", "OOM: " + e);
                fail(new Exception("内存不足，试试降低隐写深度或换小一点的封面"));
            } catch (final Throwable t) {
                android.util.Log.w("yanying", "hide fail: " + t, t);
                fail(t);
            }
        });
    }

    /** 把 .binpng 内层 PNG 还原成原始字节流：RGB 顺序拼接，去掉尾部补零 */
    private long unwrapBinPngToFile(File in, File out) throws Exception {
        java.io.InputStream s1 = new java.io.FileInputStream(in);
        com.yanying.cloak.io.PngReader.Info ii;
        try {
            ii = com.yanying.cloak.io.PngReader.readInfo(s1);
        } finally {
            closeQuietly(s1);
        }
        if (ii == null || !ii.supported) return -1;

        final java.io.OutputStream os = new java.io.BufferedOutputStream(
                new java.io.FileOutputStream(out), 1 << 16);
        final int w = ii.width;
        final byte[] rowBuf = new byte[w * 3];
        final long[] written = {0};
        java.io.InputStream s2 = new java.io.FileInputStream(in);
        try {
            com.yanying.cloak.io.PngReader.decode(s2, ii, (y, row, off, ch) -> {
                int o = 0;
                for (int x = 0; x < w; x++) {
                    int q = off + x * ch;
                    rowBuf[o++] = row[q];
                    rowBuf[o++] = row[q + 1];
                    rowBuf[o++] = row[q + 2];
                }
                os.write(rowBuf, 0, o);
                written[0] += o;
                if (y % 500 == 0) progress(88, "还原视频");
                return true;
            });
        } finally {
            closeQuietly(s2);
            try {
                os.flush();
                os.close();
            } catch (Exception ignored) {
            }
        }

        // 去掉尾部补零
        java.io.RandomAccessFile raf = new java.io.RandomAccessFile(out, "rw");
        try {
            long len = raf.length();
            long pos = len;
            byte[] buf = new byte[1 << 16];
            long last = -1;
            while (pos > 0 && last < 0) {
                long from = Math.max(0, pos - buf.length);
                int n = (int) (pos - from);
                raf.seek(from);
                raf.readFully(buf, 0, n);
                for (int i = n - 1; i >= 0; i--) {
                    if (buf[i] != 0) {
                        last = from + i;
                        break;
                    }
                }
                pos = from;
            }
            if (last >= 0 && last + 1 < len) raf.setLength(last + 1);
            return raf.length();
        } finally {
            try {
                raf.close();
            } catch (Exception ignored) {
            }
        }
    }
    // ================================================================ 计时 / 进度

    /** 同时写 logcat 和文件，避免缓冲区被冲掉 */
    private void logLine(String s) {
        android.util.Log.i("yanying", s);
        try {
            java.io.File f = new java.io.File(getExternalFilesDir(null), "timing.txt");
            java.io.FileWriter w = new java.io.FileWriter(f, true);
            w.write(s + "\n");
            w.close();
        } catch (Throwable ignored) {
        }
    }
    /** 一次任务的时间与内存快照，打到 logcat（tag=yanying） */
    private long tStage;

    private void stageStart() {
        tStage = System.currentTimeMillis();
    }

    private void stageLog(String name) {
        long now = System.currentTimeMillis();
        Runtime rt = Runtime.getRuntime();
        long usedMb = (rt.totalMemory() - rt.freeMemory()) >> 20;
        long maxMb = rt.maxMemory() >> 20;
        long pssMb = android.os.Debug.getPss() >> 10;      // KB -> MB
        long nativeMb = android.os.Debug.getNativeHeapAllocatedSize() >> 20;
        logLine(String.format(Locale.US,
                "[%s] 耗时 %dms | java %d/%dMB | native %dMB | pss %dMB",
                name, now - tStage, usedMb, maxMb, nativeMb, pssMb));
    }

    /**
     * tqdm 风格的进度：百分比 + 速率 + 剩余时间。
     * done/total 用「已处理行数」，payloadBytes 用来折算 MB/s。
     */
    private void tick(int pct, String label, long startMs, long done, long total, long payloadBytes) {
        long el = Math.max(1, System.currentTimeMillis() - startMs);
        double frac = Math.max(0.0001, (double) done / Math.max(1, total));
        double mbps = (payloadBytes / 1048576.0) * frac / (el / 1000.0);
        long etaS = Math.max(0, (long) (el / frac - el) / 1000);
        String txt = String.format(Locale.US, "%s · %.1f MB/s · 剩 %d:%02d",
                label, mbps, etaS / 60, etaS % 60);
        progress(pct, txt);
    }
    // ================================================================ 全流式藏入

    /**
     * 逐行生成像素 → 嵌入 → 滤波 → 压缩 → 落盘，全程只有几行缓冲。
     * 返回 false 表示无法流式处理（长度未知），交给老路径。
     */
    private boolean doHideStream(String password, int bits, String ext) throws Exception {
        long declared = Streams.size(this, payloadUri);
        if (declared <= 0) return false;

        long limitBytes = maxPayloadByMemory(bits);
        if (declared > limitBytes) {
            throw new Exception("文件太大：按 " + bits + " 位最多约 "
                    + Bitmaps.humanSize(limitBytes) + "，可以试试更高的位深");
        }

        final boolean enc = password != null && !password.isEmpty();
        final byte[][] saltBox = new byte[1][];
        final byte[] header = com.yanying.cloak.core.StegoPipe.buildHeader(
                ext, (int) declared, password, saltBox);
        final long containerLen = 4L + header.length + declared;

        // 输出 PNG 大约和负载同量级，先确认缓存目录放得下
        long free = CacheProvider.dir(this).getUsableSpace();
        long need = containerLen * 13 / 10;
        if (free < need) {
            throw new Exception("存储空间不足：这次需要约 " + Bitmaps.humanSize(need)
                    + "，当前只剩 " + Bitmaps.humanSize(free));
        }

        Bitmap cover = (coverUri != null)
                ? Bitmaps.decodeCapped(this, coverUri, 4_000_000L)
                : Bitmaps.defaultCover(this);
        if (cover == null) throw new Exception("默认封面读取失败");

        int w0 = cover.getWidth(), h0 = cover.getHeight();
        if (Stego.maxPayload(w0, h0, bits) < containerLen) {
            double f = Math.sqrt((containerLen + 64.0) / Math.max(1.0, Stego.maxPayload(w0, h0, bits)));
            w0 = (int) Math.ceil(w0 * f);
            h0 = (int) Math.ceil(h0 * f);
            int guard = 0;
            while (Stego.maxPayload(w0, h0, bits) < containerLen && guard++ < 60) {
                w0 = (int) Math.ceil(w0 * 1.02) + 1;
                h0 = (int) Math.ceil(h0 * 1.02) + 1;
            }
        }
        final int W = w0, H = h0;

        final int cw = cover.getWidth(), chh = cover.getHeight();
        final int[] src = new int[cw * chh];
        cover.getPixels(src, 0, cw, 0, 0, cw, chh);
        cover.recycle();

        // 缩略图边写边采样，不额外解码
        final int step = Math.max(1, Math.max(W, H) / 900);
        final int tw = Math.max(1, W / step), th = Math.max(1, H / step);
        final int[] thumbPx = new int[tw * th];

        // 关键：必须加缓冲，否则每读 1 字节就是一次系统调用（实测多花 75 秒）
        final java.io.InputStream pin = new java.io.BufferedInputStream(
                getContentResolver().openInputStream(payloadUri), 1 << 16);
        if (pin == null) throw new Exception("无法打开文件");
        final com.yanying.cloak.core.StegoPipe.Writer writer =
                new com.yanying.cloak.core.StegoPipe.Writer(W, H, bits, 0, 1, 2,
                        header, (int) declared, pin,
                        enc ? password : null, enc ? saltBox[0] : null);

        final String name = "yanying_" + System.currentTimeMillis() + ".png";
        final File out = new File(CacheProvider.dir(this), name);
        try {
            //noinspection ResultOfMethodCallIgnored
            new java.io.File(getExternalFilesDir(null), "timing.txt").delete();
        } catch (Throwable ignored) {
        }
        stageStart();
        stageLog("藏入-准备完成(画布 " + W + "x" + H + ")");
        final long encStart = System.currentTimeMillis();
        progress(45, "写入像素");
        try {
            Png.encodeRows(W, H, (y, rgba) -> {
                int sy = (int) ((long) y * chh / H);
                int rowSrc = sy * cw;
                for (int x = 0; x < W; x++) {
                    int px0 = src[rowSrc + (int) ((long) x * cw / W)];
                    int q = x * 4;
                    rgba[q] = (byte) (px0 >>> 16);
                    rgba[q + 1] = (byte) (px0 >>> 8);
                    rgba[q + 2] = (byte) px0;
                    rgba[q + 3] = (byte) 0xFF;
                }
                writer.fillRow(y, rgba, 4);
                if (y % step == 0) {
                    int ty = y / step;
                    if (ty < th) {
                        for (int x = 0; x < tw; x++) {
                            int q = (x * step) * 4;
                            thumbPx[ty * tw + x] = 0xFF000000
                                    | ((rgba[q] & 0xFF) << 16)
                                    | ((rgba[q + 1] & 0xFF) << 8)
                                    | (rgba[q + 2] & 0xFF);
                        }
                    }
                }
                if (y % 100 == 0) {
                    int pct = 45 + (int) (40L * y / H);
                    tick(pct, "生成 PNG", encStart, y, H, declared);
                }
                if (y % 1000 == 0) {
                    long el = Math.max(1, System.currentTimeMillis() - encStart);
                    logLine(String.format(Locale.US, "  行 %d/%d  %dms  %.1f MB/s",
                            y, H, el, (declared * ((double) y / H) / 1048576.0) / (el / 1000.0)));
                }
            }, out);
        } catch (Throwable t) {
            // 写了一半的产物没有意义，立刻删掉，别留成缓存垃圾
            //noinspection ResultOfMethodCallIgnored
            out.delete();
            throw t;
        } finally {
            closeQuietly(pin);
        }
        if (!writer.done()) {
            //noinspection ResultOfMethodCallIgnored
            out.delete();
            throw new Exception("画布容量不足，数据没写完");
        }

        stageLog("藏入-像素与压缩完成");
        progress(88, "整理结果");
        Bitmap preview = Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888);
        preview.setPixels(thumbPx, 0, tw, 0, 0, tw, th);
        final long outSize = out.length();
        final String info = W + " × " + H + "  ·  " + Bitmaps.humanSize(outSize)
                + "  ·  藏着 " + Bitmaps.humanSize(declared)
                + "  ·  " + bits + " bit" + (enc ? "  ·  已加密" : "  ·  未加密");

        ui.post(() -> {
            setBusy(null);
            refreshAll();
            videoFile = null;
            setOut(null, out, name, "image/png");
            pvResult.setBitmap(preview, W + " × " + H);
            resultTitle.setText("已经藏好");
            resultInfo.setText(info);
            revealResultCard();
            snack("完成，记得用 PNG 原图发送", false);
        });
        return true;
    }
    private void startReveal() {
        if (stegoImageUri == null) {
            snack("请先选择加密图片", false);
            return;
        }
        setBusy(actStego);
        progress(8, "读取像素");
        final String password = pwText();

        // 优先走全流式解码：不产生整张 Bitmap，内存与图片大小无关
        if (revealStream(password)) return;

        worker.execute(() -> {
            try {
                Bitmap b = Bitmaps.decodeFull(MainActivity.this, stegoImageUri);
                final int w = b.getWidth(), h = b.getHeight();
                // 和藏入时同源：都走 Bitmap -> 原生缓冲，保证逐字节一致
                java.nio.ByteBuffer px = java.nio.ByteBuffer.allocateDirect(w * h * 4);
                b.copyPixelsToBuffer(px);
                final int[] ch = probeChannelOffsets(b, px);
                b.recycle();
                progress(40, "查找数据");

                Stego.Decoded dec = null;
                Stego.StegoException lastErr = null;
                for (int bits = 1; bits <= 8; bits++) {
                    byte[] c = Stego.extractBuf(px, w, h, bits, ch[0], ch[1], ch[2]);

                    if (c == null) continue;
                    try {
                        dec = Stego.parse(c, password);
                        break;
                    } catch (Stego.StegoException e) {
                        lastErr = e;
                    }
                }
                if (dec == null) {
                    throw lastErr != null ? lastErr : new Stego.StegoException("没有找到隐藏数据");
                }
                progress(75, "解出文件");

                byte[] data = dec.data;
                final int dataLen0 = dec.len;
                String ext = dec.ext;
                if (ext.endsWith(".binpng")) {
                    byte[] raw = unwrapBinPng(data);
                    if (raw != null) {
                        data = raw;
                        ext = ext.substring(0, ext.length() - ".binpng".length());
                    }
                }

                final byte[] outData = data;
                final int outLen = data == dec.data ? dataLen0 : data.length;
                final String outExt = ext;
                final String fMime = Streams.mimeOf(ext);
                final String fname = "yanying_" + System.currentTimeMillis() + "." + ext;
                final int fw = w, fh = h;
                final boolean isVideo = isVideoExt(ext);

                File vFile = null;
                Bitmap vFrame = null;
                long vDur = -1;
                if (isVideo) {
                    progress(88, "准备视频");
                    vFile = new File(CacheProvider.dir(MainActivity.this), fname);
                    FileOutputStream fos = new FileOutputStream(vFile);
                    fos.write(outData);
                    fos.close();
                    vFrame = Bitmaps.videoFrame(vFile, 900);
                    vDur = Bitmaps.videoDuration(vFile);
                }
                final File fVideo = vFile;
                final Bitmap fFrame = vFrame;
                final long fDur = vDur;

                // 大负载不再留在 Java 堆：直接落到缓存文件，保存/分享走流拷贝。
                // 视频上面已经写好了同一个文件，不要重复写一遍。
                File bigFile = fVideo;
                if (bigFile == null && outLen > (32 << 20)) {
                    bigFile = new File(CacheProvider.dir(MainActivity.this), fname);
                    FileOutputStream bfos = new FileOutputStream(bigFile);
                    try {
                        bfos.write(outData, 0, outLen);
                    } finally {
                        bfos.close();
                    }
                }
                final File fBig = bigFile;

                ui.post(() -> {
                    setBusy(null);
                    refreshAll();
                    setOut(fBig == null ? outData : null, fBig, fname, fMime);
                    videoFile = fVideo;

                    if (isVideo && fFrame != null) {
                        String dur = fDur > 0
                                ? String.format(Locale.US, "%d:%02d", fDur / 60000, (fDur / 1000) % 60)
                                : "视频";
                        pvResult.setBitmap(fFrame, "▶ " + dur);
                        resultTitle.setText("已经取出（视频）");
                        resultInfo.setText(fw + " × " + fh + "  ·  " + outExt.toUpperCase(Locale.US)
                                + "  ·  " + Bitmaps.humanSize(outData.length)
                                + "\n点击封面即可播放");
                    } else {
                        pvResult.setFile(fname, Bitmaps.humanSize(outData.length),
                                outExt.toUpperCase(Locale.US));
                        resultTitle.setText("已经取出");
                        resultInfo.setText(fw + " × " + fh + "  ·  " + outExt.toUpperCase(Locale.US)
                                + "  ·  " + Bitmaps.humanSize(outData.length));
                    }
                    revealResultCard();
                    snack("提取成功", false);
                });
            } catch (OutOfMemoryError e) {
                fail(new Exception("图片太大，内存不足"));
            } catch (final Throwable t) {
                fail(t);
            }
        });
    }

    private static boolean isVideoExt(String ext) {
        if (ext == null) return false;
        String e = ext.toLowerCase(Locale.US);
        return e.equals("mp4") || e.equals("webm") || e.equals("mov") || e.equals("m4v")
                || e.equals("3gp") || e.equals("mkv") || e.equals("avi");
    }

    /** 原站给视频套的 .binpng：把 PNG 的 RGB 逐字节还原成原始字节流 */
    private static byte[] unwrapBinPng(byte[] data) {
        try {
            Bitmap b = android.graphics.BitmapFactory.decodeByteArray(data, 0, data.length);
            if (b == null) return null;
            int w = b.getWidth(), h = b.getHeight();
            int[] px = new int[w * h];
            b.getPixels(px, 0, w, 0, 0, w, h);
            b.recycle();
            byte[] out = new byte[w * h * 3];
            int p = 0;
            for (int i = 0; i < px.length; i++) {
                out[p++] = (byte) (px[i] >> 16);
                out[p++] = (byte) (px[i] >> 8);
                out[p++] = (byte) px[i];
            }
            int end = out.length - 1;
            while (end >= 0 && out[end] == 0) end--;
            byte[] trimmed = new byte[end + 1];
            System.arraycopy(out, 0, trimmed, 0, end + 1);
            return trimmed;
        } catch (Throwable t) {
            return null;
        }
    }

    // ================================================================ 结果

    private void revealResultCard() {
        resultCard.setVisibility(View.VISIBLE);
        resultCard.setAlpha(0f);
        resultCard.setTranslationY(Kit.dp(this, 18));
        resultCard.setScaleX(0.985f);
        resultCard.setScaleY(0.985f);
        resultCard.animate().alpha(1f).translationY(0f).scaleX(1f).scaleY(1f)
                .setDuration(300)
                .setInterpolator(new android.view.animation.DecelerateInterpolator(1.5f))
                .start();
        collapseCardLater(resultCard);
    }

    private void collapseCardLater(final View v) {
        root.postDelayed(() -> {
            int[] loc = new int[2];
            v.getLocationInWindow(loc);
            int target = loc[1] - Kit.dp(MainActivity.this, 90);
            if (target > currentScroll()) smoothScrollTo(target);
        }, 60);
    }

    private void scrollToAlbum() {
        if (albumTitle.getVisibility() != View.VISIBLE) return;
        root.postDelayed(() -> {
            int[] loc = new int[2];
            albumTitle.getLocationInWindow(loc);
            smoothScrollTo(Math.max(0, loc[1] - Kit.dp(MainActivity.this, 70)));
        }, 80);
    }

    private int currentScroll() {
        View sv = (View) content.getParent();
        return sv.getScrollY();
    }

    private void smoothScrollTo(int y) {
        final View sv = (View) content.getParent();
        android.animation.ValueAnimator a = android.animation.ValueAnimator.ofInt(sv.getScrollY(), y);
        a.setDuration(320);
        a.addUpdateListener(va -> sv.scrollTo(0, (Integer) va.getAnimatedValue()));
        a.start();
    }

    private void hideResult() {
        if (resultCard != null) resultCard.setVisibility(View.GONE);
    }

    // ================================================================ 保存/分享

    /** 设置当前结果。bytes 与 file 互斥，避免保存时拿错数据 */
    private void setOut(byte[] bytes, java.io.File file, String name, String mime) {
        // 新结果顶上来了，上一个结果文件就没用了 —— 缓存里最多留一份
        File old = outFile;
        File oldVideo = videoFile;
        outBytes = bytes;
        outFile = file;
        outName = name;
        outMime = mime;
        if (old != null && !old.equals(file)) {
            //noinspection ResultOfMethodCallIgnored
            old.delete();
        }
        if (oldVideo != null && !oldVideo.equals(file) && !oldVideo.equals(old)) {
            //noinspection ResultOfMethodCallIgnored
            oldVideo.delete();
        }
        videoFile = null;
    }

    private void doSave() {
        if (outBytes == null && outFile == null) return;
        final byte[] data = outBytes;
        final java.io.File file = outFile;
        final String name = outName;
        final String mime = outMime;
        if (Build.VERSION.SDK_INT < 29) {
            // Android 8/9 没有分区存储，写公共目录要权限，这里退回系统文件选择器
            Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType(mime);
            i.putExtra(Intent.EXTRA_TITLE, name);
            i.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            startActivityForResult(i, REQ_SAVE);
            return;
        }
        // 像浏览器一样：图片/视频直接进相册，其它进下载目录，不用选目录
        worker.execute(() -> {
            try {
                final String where = file != null
                        ? Streams.saveToPublicFromFile(this, file, name, mime)
                        : Streams.saveToPublic(this, data, name, mime);
                ui.post(() -> snack("已保存到" + where + "：" + name, false));
            } catch (final Throwable t) {
                android.util.Log.w("yanying", "save fail " + t);
                ui.post(() -> snack("保存失败：" + msg(t), true));
            }
        });
    }

    private void doShare() {
        if (outBytes == null && outFile == null) return;
        try {
            File f;
            if (outFile != null && outFile.exists()) {
                f = outFile;
            } else {
                File dir = CacheProvider.dir(this);
                f = new File(dir, outName);
                FileOutputStream fos = new FileOutputStream(f);
                fos.write(outBytes);
                fos.close();
            }
            Uri u = CacheProvider.uriFor(f);
            Intent send = new Intent(Intent.ACTION_SEND);
            send.setType(outMime);
            send.putExtra(Intent.EXTRA_STREAM, u);
            send.setClipData(ClipData.newRawUri("", u));
            send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(send, "分享"));
        } catch (Throwable t) {
            snack("分享失败：" + msg(t), true);
        }
    }

    private void snack(String m, boolean error) {
        Snack.show(root, m, error);
    }
}
