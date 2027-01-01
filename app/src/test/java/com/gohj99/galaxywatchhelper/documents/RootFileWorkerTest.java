package com.gohj99.galaxywatchhelper.documents;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeNoException;

/** Exercises the root worker's real filesystem and wire operations using isolated host folders. */
public class RootFileWorkerTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void oneRequestReturnsTheEntireDirectoryInNameOrder() throws Exception {
        File root = temporary.newFolder("storage");
        Files.createDirectory(root.toPath().resolve("Albums"));
        Files.writeString(root.toPath().resolve("b.txt"), "abc");
        for (int i = 1023; i >= 0; --i) {
            Files.createFile(root.toPath().resolve("File-" + (10000 + i)));
        }
        Files.createDirectory(root.toPath().resolve("照片"));
        try (RootFileWorker worker = new RootFileWorker(root)) {
            DataInputStream stream = request(worker, RootFileWorker.LIST, out -> out.writeUTF(""));
            assertEntry(stream, "Albums", RootFileWorker.DIRECTORY, 0);
            assertEntry(stream, "b.txt", RootFileWorker.FILE, 3);
            for (int i = 0; i < 1024; ++i) {
                assertEntry(stream, "File-" + (10000 + i), RootFileWorker.FILE, 0);
            }
            assertEntry(stream, "照片", RootFileWorker.DIRECTORY, 0);
            assertEquals(RootFileWorker.END, stream.readInt());
            assertEquals(0, stream.available());
            assertEquals(RootFileWorker.NOT_DIRECTORY, request(worker, RootFileWorker.LIST,
                    out -> out.writeUTF("b.txt")).readInt());
            assertEquals(RootFileWorker.END, request(worker, RootFileWorker.LIST,
                    out -> out.writeUTF("Albums")).readInt());
        }
    }

    @Test public void onlyBrowserCanListSystemAndAllOtherOperationsStayInStorage() throws Exception {
        File root = temporary.newFolder("storage");
        File system = temporary.newFolder("system");
        Files.writeString(system.toPath().resolve("outside.txt"), "outside");
        try (RootFileWorker provider = new RootFileWorker(root)) {
            assertThrows(IOException.class, () -> request(provider, RootFileWorker.LIST_SYSTEM,
                    out -> out.writeUTF("")));
        }
        try (RootFileWorker browser = new RootFileWorker(root, system)) {
            DataInputStream stream = request(browser, RootFileWorker.LIST_SYSTEM, out -> out.writeUTF(""));
            assertFalse(assertEntry(stream, "outside.txt", RootFileWorker.FILE, 7));
            assertEquals(RootFileWorker.END, stream.readInt());
            assertThrows(IOException.class, () -> request(browser, RootFileWorker.LIST_SYSTEM,
                    out -> out.writeUTF("../storage")));
            assertThrows(IOException.class, () -> request(browser, RootFileWorker.DELETE,
                    out -> out.writeUTF("outside.txt")));
            assertThrows(IOException.class, () -> open(browser, "outside.txt", "r"));
            assertEquals(RootFileWorker.END, request(browser, RootFileWorker.LIST, out -> out.writeUTF("")).readInt());
        }
        assertEquals("outside", Files.readString(system.toPath().resolve("outside.txt")));
    }

    private static boolean assertEntry(DataInputStream in, String name, int type, long size) throws IOException {
        assertEquals(type, in.readInt());
        assertEquals(name, in.readUTF());
        assertEquals(size, in.readLong());
        assertTrue(in.readLong() > 0);
        return in.readBoolean();
    }

    @Test public void traversalAndAbsolutePathsCannotReadOutsideStorage() throws Exception {
        File root = temporary.newFolder("storage");
        File outside = temporary.newFile("outside.txt");
        Files.writeString(outside.toPath(), "private");
        try (RootFileWorker worker = new RootFileWorker(root)) {
            for (String id : new String[]{"../outside.txt", "nested/../../outside.txt", "/outside.txt", "./file", "nested//file"}) {
                assertThrows(IOException.class, () -> request(worker, RootFileWorker.STAT, out -> out.writeUTF(id)));
            }
            assertThrows(IOException.class, () -> create(worker, "", "../outside.txt", false));
        }
        assertEquals("private", Files.readString(outside.toPath()));
    }

    @Test public void duplicateCreationPreservesTheExistingFile() throws Exception {
        File root = temporary.newFolder("storage");
        Files.writeString(root.toPath().resolve("notes.txt"), "keep me");
        try (RootFileWorker worker = new RootFileWorker(root)) {
            assertEquals("notes (1).txt", create(worker, "", "notes.txt", false));
            assertEquals("notes (2).txt", create(worker, "", "notes.txt", false));
        }
        assertEquals("keep me", Files.readString(root.toPath().resolve("notes.txt")));
    }

    @Test public void renameDoesNotReplaceAnotherFile() throws Exception {
        File root = temporary.newFolder("storage");
        Files.writeString(root.toPath().resolve("source.txt"), "source");
        Files.writeString(root.toPath().resolve("target.txt"), "target");
        try (RootFileWorker worker = new RootFileWorker(root)) {
            assertThrows(IOException.class, () -> request(worker, RootFileWorker.RENAME, out -> {
                out.writeUTF("source.txt"); out.writeUTF("target.txt");
            }));
            assertEquals("renamed.txt", request(worker, RootFileWorker.RENAME, out -> {
                out.writeUTF("source.txt"); out.writeUTF("renamed.txt");
            }).readUTF());
        }
        assertEquals("target", Files.readString(root.toPath().resolve("target.txt")));
        assertEquals("source", Files.readString(root.toPath().resolve("renamed.txt")));
    }

    @Test public void randomAccessReadsWritesSyncAndEofKeepFileContentsCorrect() throws Exception {
        File root = temporary.newFolder("storage");
        Files.writeString(root.toPath().resolve("data.bin"), "abcdefghij");
        try (RootFileWorker worker = new RootFileWorker(root)) {
            open(worker, "data.bin", "rw");
            write(worker, 3, "XYZ");
            assertEquals("cXYZg", read(worker, 2, 5));
            assertEquals(10L, request(worker, RootFileWorker.SIZE, out -> {}).readLong());
            assertEquals("", read(worker, 10, 5));
            request(worker, RootFileWorker.SYNC, out -> {});
        }
        assertEquals("abcXYZghij", Files.readString(root.toPath().resolve("data.bin")));
    }

    @Test public void truncateAndAppendModesMatchDocumentOutputStreams() throws Exception {
        File root = temporary.newFolder("storage");
        Files.writeString(root.toPath().resolve("data.bin"), "old contents");
        try (RootFileWorker worker = new RootFileWorker(root)) {
            open(worker, "data.bin", "rwt");
            assertEquals(0L, request(worker, RootFileWorker.SIZE, out -> {}).readLong());
            write(worker, 0, "a");
        }
        try (RootFileWorker worker = new RootFileWorker(root)) {
            open(worker, "data.bin", "wa");
            write(worker, 0, "bc");
        }
        assertEquals("abc", Files.readString(root.toPath().resolve("data.bin")));
    }

    @Test public void invalidIoRangesAreRejectedBeforeReadingOrWriting() throws Exception {
        File root = temporary.newFolder("storage");
        Files.writeString(root.toPath().resolve("data.bin"), "unchanged");
        try (RootFileWorker worker = new RootFileWorker(root)) {
            open(worker, "data.bin", "rw");
            assertThrows(IOException.class, () -> request(worker, RootFileWorker.READ, out -> {
                out.writeLong(-1); out.writeInt(1);
            }));
            assertThrows(IOException.class, () -> request(worker, RootFileWorker.READ, out -> {
                out.writeLong(0); out.writeInt(RootFileWorker.MAX_IO + 1);
            }));
            assertThrows(IOException.class, () -> request(worker, RootFileWorker.WRITE, out -> {
                out.writeLong(Long.MAX_VALUE); out.writeInt(1); out.writeByte(0);
            }));
        }
        assertEquals("unchanged", Files.readString(root.toPath().resolve("data.bin")));
    }

    @Test public void recursiveDeletionCannotDeleteOrRenameStorageRoot() throws Exception {
        File root = temporary.newFolder("storage");
        Files.writeString(root.toPath().resolve("keep.txt"), "keep");
        try (RootFileWorker worker = new RootFileWorker(root)) {
            assertThrows(IOException.class, () -> request(worker, RootFileWorker.DELETE, out -> out.writeUTF("")));
            assertThrows(IOException.class, () -> request(worker, RootFileWorker.RENAME, out -> {
                out.writeUTF(""); out.writeUTF("renamed");
            }));
            assertEquals("folder", create(worker, "", "folder", true));
            assertEquals("folder/child.txt", create(worker, "folder", "child.txt", false));
            request(worker, RootFileWorker.DELETE, out -> out.writeUTF("folder"));
        }
        assertFalse(root.toPath().resolve("folder").toFile().exists());
        assertEquals("keep", Files.readString(root.toPath().resolve("keep.txt")));
    }

    @Test public void symbolicLinksCannotEscapeTheGrantedStorage() throws Exception {
        File root = temporary.newFolder("storage");
        Path outside = temporary.newFolder("outside").toPath();
        Files.writeString(outside.resolve("private.txt"), "private");
        Path link = root.toPath().resolve("link");
        try { Files.createSymbolicLink(link, outside); }
        catch (IOException | UnsupportedOperationException | SecurityException unavailable) {
            assumeNoException("Host does not permit creating symbolic links", unavailable);
        }
        try (RootFileWorker worker = new RootFileWorker(root)) {
            assertThrows(IOException.class, () -> request(worker, RootFileWorker.STAT,
                    out -> out.writeUTF("link/private.txt")));
            assertEquals(0, request(worker, RootFileWorker.LIST, out -> out.writeUTF("")).readInt());
        } finally { Files.deleteIfExists(link); }
        assertEquals("private", Files.readString(outside.resolve("private.txt")));
    }

    private static String create(RootFileWorker worker, String parent, String name, boolean folder) throws IOException {
        return request(worker, RootFileWorker.CREATE, out -> {
            out.writeUTF(parent); out.writeUTF(name); out.writeBoolean(folder);
        }).readUTF();
    }

    private static void open(RootFileWorker worker, String id, String mode) throws IOException {
        request(worker, RootFileWorker.OPEN, out -> { out.writeUTF(id); out.writeUTF(mode); });
    }

    private static void write(RootFileWorker worker, long offset, String text) throws IOException {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        assertEquals(bytes.length, request(worker, RootFileWorker.WRITE, out -> {
            out.writeLong(offset); out.writeInt(bytes.length); out.write(bytes);
        }).readInt());
    }

    private static String read(RootFileWorker worker, long offset, int size) throws IOException {
        DataInputStream response = request(worker, RootFileWorker.READ, out -> {
            out.writeLong(offset); out.writeInt(size);
        });
        int length = response.readInt();
        byte[] bytes = new byte[length]; response.readFully(bytes);
        return new String(bytes, StandardCharsets.UTF_8);
    }

    private interface Request { void write(DataOutputStream out) throws IOException; }

    private static DataInputStream request(RootFileWorker worker, int operation, Request request) throws IOException {
        ByteArrayOutputStream inputBytes = new ByteArrayOutputStream();
        request.write(new DataOutputStream(inputBytes));
        ByteArrayOutputStream outputBytes = new ByteArrayOutputStream();
        worker.handle(operation, new DataInputStream(new ByteArrayInputStream(inputBytes.toByteArray())),
                new DataOutputStream(outputBytes));
        DataInputStream response = new DataInputStream(new ByteArrayInputStream(outputBytes.toByteArray()));
        assertTrue("Worker response must begin with success", response.readBoolean());
        return response;
    }
}
