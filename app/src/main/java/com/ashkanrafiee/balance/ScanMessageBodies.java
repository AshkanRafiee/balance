package com.ashkanrafiee.balance;

import android.content.Context;
import android.util.Base64;
import android.util.Log;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

/** Keeps raw SMS text off heap when a scan exceeds its small in-memory budget. */
final class ScanMessageBodies implements AutoCloseable {
    private static final long MEMORY_BUDGET = 512 * 1024;
    private static final int CACHE_MAX_CHARS = 8 * 1024;
    private final Context context;
    private final long budget;
    private long retainedBytes;
    private RandomAccessFile file;
    private EncryptedRowCodec codec;
    private Body lastRead;
    private String lastText;
    private Failure failure;

    ScanMessageBodies(Context context) {
        this(context, MEMORY_BUDGET);
    }

    ScanMessageBodies(Context context, long budget) {
        this.context = context;
        this.budget = budget;
    }

    static final class Failure extends IllegalStateException {
        private Failure(Exception cause) {
            super("Temporary scan storage failed", cause);
        }
    }

    record Body(ScanMessageBodies store, String text, long offset, int length, boolean utf16) {}

    Body stage(String text) {
        check();
        if (text == null) return null;
        long bytes = 40L + 2L * text.length();
        if (bytes <= budget - retainedBytes) {
            retainedBytes += bytes;
            return new Body(null, text, 0, 0, false);
        }
        try {
            if (file == null) open();
            long offset = file.length();
            boolean utf16 = hasUnpairedSurrogate(text);
            String payload = utf16 ? Base64.encodeToString(codeUnits(text), Base64.NO_WRAP) : text;
            byte[] encrypted = codec.encrypt(payload, Long.toString(offset))
                .getBytes(StandardCharsets.US_ASCII);
            file.seek(offset);
            file.write(encrypted);
            return new Body(this, null, offset, encrypted.length, utf16);
        } catch (Exception e) {
            throw failure = new Failure(e);
        }
    }

    static String read(Object value) {
        if (value instanceof Body body) {
            return body.store == null ? body.text : body.store.readSpilled(body);
        }
        return (String) value;
    }

    private String readSpilled(Body body) {
        check();
        if (lastRead == body) return lastText;
        try {
            byte[] encrypted = new byte[body.length];
            file.seek(body.offset);
            file.readFully(encrypted);
            String text = codec.decrypt(new String(encrypted, StandardCharsets.US_ASCII),
                Long.toString(body.offset));
            if (body.utf16) {
                text = ByteBuffer.wrap(Base64.decode(text, Base64.NO_WRAP)).asCharBuffer().toString();
            }
            lastRead = text.length() <= CACHE_MAX_CHARS ? body : null;
            lastText = lastRead == null ? null : text;
            return text;
        } catch (Exception e) {
            throw failure = new Failure(e);
        }
    }

    /** Preserve raw Java UTF-16 code units even for malformed provider text. */
    static byte[] codeUnits(String text) {
        ByteBuffer buffer = ByteBuffer.allocate(Math.multiplyExact(text.length(), 2));
        buffer.asCharBuffer().put(text);
        return buffer.array();
    }

    private static boolean hasUnpairedSurrogate(String text) {
        for (int i = 0; i < text.length(); i++) {
            char next = text.charAt(i);
            if (!Character.isSurrogate(next)) continue;
            if (!Character.isHighSurrogate(next) || ++i == text.length()
                    || !Character.isLowSurrogate(text.charAt(i))) return true;
        }
        return false;
    }

    void check() {
        if (failure != null) throw failure;
    }

    private void open() throws IOException {
        codec = EncryptedRowCodec.ephemeral("sms-scan");
        File scratch = File.createTempFile("balance-scan-", ".tmp", context.getCacheDir());
        try {
            file = new RandomAccessFile(scratch, "rw");
        } finally {
            // Android keeps the open descriptor usable after unlink. Process death then reclaims
            // the file even if the scan never reaches close(), and the key only exists in memory.
            if (!scratch.delete()) throw new IOException("Could not unlink scan scratch file");
        }
    }

    @Override public void close() {
        lastRead = null;
        lastText = null;
        if (codec != null) {
            codec.close();
            codec = null;
        }
        if (file != null) {
            try {
                file.close();
            } catch (IOException e) {
                Log.w("BalanceData", "Could not close temporary scan file");
            } finally {
                file = null;
            }
        }
    }
}
