package com.moecus.threader;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ImageDecoder;
import android.net.Uri;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Pictures for posts. A picked picture is copied into the app's own private folder
 * (files/images: the gallery and other apps do not see it), made small enough for Bluesky
 * (a JPEG of at most {@link #MAX_BYTES}, at most {@link #MAX_SIDE} px on its long side, turned
 * the right way up), and deleted once its post is out, or when it is taken off the post.
 *
 * <p>A picture is described to the page and the queue as {f: file name, w, h, alt}.
 */
final class Images {
    /** Bluesky takes pictures up to about 1 MB; a little room is left. */
    static final int MAX_BYTES = 950_000;
    static final int MAX_SIDE = 2000;
    /** Bluesky shows up to four pictures in a post. */
    static final int PER_POST = 4;
    private static final Pattern NAME = Pattern.compile("[0-9a-f-]{36}\\.jpg");

    private Images() {}

    static File dir(Context c) {
        File d = new File(c.getFilesDir(), "images");
        //noinspection ResultOfMethodCallIgnored
        d.mkdirs();
        return d;
    }

    /** The file of a picture, or null for a name that is not one of ours. */
    static File file(Context c, String name) {
        if (name == null || !NAME.matcher(name).matches()) return null;
        return new File(dir(c), name);
    }

    /** Copies the picture at {@code uri} (from the picker) into the app's folder. */
    static JSONObject importUri(Context c, Uri uri) throws IOException, JSONException {
        ImageDecoder.Source src = ImageDecoder.createSource(c.getContentResolver(), uri);
        // Decoded straight at the final size (keeps memory low); ImageDecoder turns it by its EXIF data.
        Bitmap bmp = ImageDecoder.decodeBitmap(src, (decoder, info, s) -> {
            int w = info.getSize().getWidth(), h = info.getSize().getHeight();
            double scale = Math.min(1.0, (double) MAX_SIDE / Math.max(w, h));
            decoder.setTargetSize(Math.max(1, (int) Math.round(w * scale)), Math.max(1, (int) Math.round(h * scale)));
            decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
        });
        try {
            bmp = opaque(bmp); // JPEG has no transparency: a transparent PNG goes onto white
            byte[] jpeg = null;
            for (int round = 0; round < 6; round++) {
                for (int q = 90; q >= 55; q -= 10) {
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    bmp.compress(Bitmap.CompressFormat.JPEG, q, out);
                    if (out.size() <= MAX_BYTES) {
                        jpeg = out.toByteArray();
                        break;
                    }
                }
                if (jpeg != null) break;
                Bitmap smaller = Bitmap.createScaledBitmap(bmp, Math.max(1, bmp.getWidth() * 4 / 5), Math.max(1, bmp.getHeight() * 4 / 5), true);
                if (smaller != bmp) bmp.recycle();
                bmp = smaller;
            }
            if (jpeg == null) throw new IOException("Картинка слишком большая.");
            String name = UUID.randomUUID() + ".jpg";
            try (FileOutputStream out = new FileOutputStream(new File(dir(c), name))) {
                out.write(jpeg);
            }
            return new JSONObject().put("f", name).put("w", bmp.getWidth()).put("h", bmp.getHeight()).put("alt", "");
        } finally {
            bmp.recycle();
        }
    }

    private static Bitmap opaque(Bitmap b) {
        if (!b.hasAlpha()) return b;
        Bitmap out = Bitmap.createBitmap(b.getWidth(), b.getHeight(), Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(out);
        canvas.drawColor(Color.WHITE);
        canvas.drawBitmap(b, 0, 0, null);
        b.recycle();
        return out;
    }

    static byte[] read(Context c, String name) throws IOException {
        File f = file(c, name);
        if (f == null || !f.isFile()) throw new IOException("Картинка пропала с телефона. Уберите её из поста и добавьте заново.");
        byte[] b = new byte[(int) f.length()];
        try (FileInputStream in = new FileInputStream(f)) {
            int n = 0;
            while (n < b.length) {
                int r = in.read(b, n, b.length - n);
                if (r < 0) break;
                n += r;
            }
        }
        return b;
    }

    static void delete(Context c, String name) {
        File f = file(c, name);
        //noinspection ResultOfMethodCallIgnored
        if (f != null) f.delete();
    }

    /**
     * Deletes pictures no post refers to any more (left behind by a crash, say). Pictures
     * added in the last hour stay: one may be on its way into a post right now.
     */
    static void clean(Context c, Set<String> keep) {
        File[] files = dir(c).listFiles();
        if (files == null) return;
        long hour = System.currentTimeMillis() - 60 * 60 * 1000L;
        for (File f : files) {
            if (!keep.contains(f.getName()) && f.lastModified() < hour) {
                //noinspection ResultOfMethodCallIgnored
                f.delete();
            }
        }
    }
}
