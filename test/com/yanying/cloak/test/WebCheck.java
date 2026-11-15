package com.yanying.cloak.test;

import com.yanying.cloak.core.StegoPipe;
import com.yanying.cloak.io.PngReader;

import java.io.*;

public class WebCheck {
    public static void main(String[] a) throws Exception {
        File f = new File(a[0]);
        String pw = a.length > 1 ? a[1] : "";
        InputStream in = new FileInputStream(f);
        PngReader.Info info = PngReader.readInfo(in);
        in.close();
        System.out.println("尺寸 " + info.width + "x" + info.height + " ch=" + info.channels
                + " supported=" + info.supported + " " + info.why());

        for (int bits = 1; bits <= 8; bits++) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            StegoPipe.Reader r = new StegoPipe.Reader(info.width, info.height, bits,
                    0, 1, 2, pw, out);
            InputStream s = new FileInputStream(f);
            final long t0 = System.currentTimeMillis();
            try {
                PngReader.decode(s, info, (y, row, off, c) -> r.feedRow(y, row, off, c) && !r.finished());
            } catch (Throwable t) {
                System.out.println("bits=" + bits + " 解码异常: " + t);
                s.close();
                continue;
            }
            s.close();
            long ms = System.currentTimeMillis() - t0;
            StegoPipe.Header h = r.header();
            System.out.println("bits=" + bits + " -> " + (h == null
                    ? ("null  fail=" + r.fail())
                    : ("ext=" + h.ext + " len=" + h.payloadLen + " enc=" + h.enc
                        + " 解出=" + r.payloadWritten() + "B finished=" + r.finished()))
                    + "  " + ms + "ms");
            if (h != null) break;
        }
    }
}