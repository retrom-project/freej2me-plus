package org.recompile.mobile;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.Collections;
import javax.microedition.rms.RecordStore;

/** Real RMS API, with an untouched record's timestamp detecting full rewrites. */
public final class MiniJvmRecordStoreTest {
    public static void main(String[] args) throws Exception {
        System.setProperty("file.encoding", Mobile.textEncoding);
        MobilePlatform platform = new MobilePlatform(240, 320);
        Mobile.setPlatform(platform, new Runnable() {public void run() {}});
        Path directory = Files.createTempDirectory("freej2me-rms-test-");
        platform.dataPath = directory.toString() + File.separator;
        platform.loader = new MIDletLoader(new File(args[0]).toURI().toURL(), Collections.<String, String>emptyMap());
        String name = "通用存档";
        RecordStore store = RecordStore.openRecordStore(name, true);
        int first = store.addRecord(new byte[] {1}, 0, 1);
        Path record = Files.walk(directory).filter(p -> p.toString().endsWith("." + first)).findFirst().get();
        FileTime sentinel = FileTime.fromMillis(1000000000000L);
        Files.setLastModifiedTime(record, sentinel);
        for (int i = 0; i < 100; i++) store.addRecord(new byte[] {(byte) i}, 0, 1);
        if (!Files.getLastModifiedTime(record).equals(sentinel)) throw new AssertionError("RMS rewrote an unchanged record");
        int empty = store.addRecord(null, 0, 0);
        store.setRecord(first, new byte[] {9, 8}, 0, 2);
        store.deleteRecord(2);
        RecordStore shared = RecordStore.openRecordStore(name, false);
        if (shared != store || shared.getRecord(first)[0] != 9) throw new AssertionError("Shared store lost a write");
        shared.closeRecordStore();
        store.closeRecordStore();
        store = RecordStore.openRecordStore(name, false);
        if (store.getRecord(first).length != 2 || store.getRecord(first)[1] != 8 || store.getRecordSize(empty) != 0 || store.getNumRecords() != 101)
            throw new AssertionError("RMS did not persist add/overwrite/delete/empty records");
        // Verify getRecord(id, buf, offset) after an earlier record deletion (id != vector index).
        byte[] outBuf = new byte[4];
        int copied = store.getRecord(3, outBuf, 1);
        if (copied != 1 || outBuf[1] != 1) throw new AssertionError("getRecord(id, buf, offset) misaddressed recordId");
        if (store.getRecord(empty, outBuf, 0) != 0) throw new AssertionError("getRecord(empty, buf, offset) failed");
        if (store.getLastModified() <= 0) throw new AssertionError("lastModified was not persisted");
        store.closeRecordStore();
        RecordStore.deleteRecordStore(name);

        // Special characters in store name (quotes, backslash, comma, brackets, newline, control char, Base64 '/' bytes)
        String special = "save\"\\,a[1,2]\n\u0001???end";
        RecordStore specialStore = RecordStore.openRecordStore(special, true);
        int sid = specialStore.addRecord(new byte[] {42, 43}, 0, 2);
        long savedTime = specialStore.getLastModified();
        specialStore.closeRecordStore();
        String[] listed = RecordStore.listRecordStores();
        boolean foundSpecial = false;
        if (listed != null) for (String s : listed) if (special.equals(s)) foundSpecial = true;
        if (!foundSpecial) throw new AssertionError("Special-character record store name failed JSON round-trip");
        specialStore = RecordStore.openRecordStore(special, false);
        if (specialStore.getLastModified() != savedTime || specialStore.getRecord(sid)[1] != 43) {
            throw new AssertionError("Special-character record store reload failed");
        }
        specialStore.closeRecordStore();
        RecordStore.deleteRecordStore(special);

        // Verify strict JSON parsing rejects truncated JSON and supports nested objects.
        java.lang.reflect.Method parseJson = RecordStore.class.getDeclaredMethod("parseJsonObject", String.class);
        parseJson.setAccessible(true);
        java.util.Map<?, ?> nested = (java.util.Map<?, ?>) parseJson.invoke(null, "{\"extra\":{\"a\":1},\"recordName\":\"ok\"}");
        if (!"ok".equals(nested.get("recordName"))) throw new AssertionError("Nested JSON object parsing failed");
        for (String badJson : new String[] { "{\"rmsVersion\":\"1.0.0\",\"ids\":[1", "{\"a\":1", "{\"a\":1} trailing" }) {
            boolean rejected = false;
            try { parseJson.invoke(null, badJson); }
            catch (java.lang.reflect.InvocationTargetException expected) {
                if (expected.getCause() instanceof IllegalArgumentException) rejected = true;
            }
            if (!rejected) throw new AssertionError("Malformed JSON accepted: " + badJson);
        }

        // Create -> close -> delete -> reopen -> addRecord must always assign 1-based record IDs (never 0).
        RecordStore recreated = RecordStore.openRecordStore("down", true);
        recreated.closeRecordStore();
        RecordStore.deleteRecordStore("down");
        recreated = RecordStore.openRecordStore("down", true);
        for (int i = 1; i <= 6; i++) {
            int rid = recreated.addRecord(new byte[] {(byte) (i * 10)}, 0, 1);
            if (rid != i) throw new AssertionError("Expected 1-based record ID " + i + ", got " + rid);
        }
        recreated.closeRecordStore();
        recreated = RecordStore.openRecordStore("down", false);
        for (int i = 1; i <= 6; i++) {
            byte[] got = recreated.getRecord(i);
            if (got.length != 1 || got[0] != (byte) (i * 10)) throw new AssertionError("Recreated record " + i + " mismatch");
        }
        recreated.closeRecordStore();
        RecordStore.deleteRecordStore("down");
        System.out.println("RMS_DELTA_PERSISTENCE_VERIFIED");
    }
}
