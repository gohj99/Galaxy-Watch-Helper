package com.gohj99.galaxywatchhelper.documents;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Arrays;

/** Launched by su/app_process. Private stdin/stdout protocol; no exported socket or Binder. */
@androidx.annotation.Keep
public final class RootFileWorker implements Closeable {
    public static final int MAGIC = 0x47574844, VERSION = 2;
    public static final int LIST = 1, STAT = 2, CREATE = 3, RENAME = 4, DELETE = 5;
    public static final int OPEN = 6, READ = 7, WRITE = 8, SIZE = 9, SYNC = 10, CLOSE = 11;
    public static final int LIST_SYSTEM = 12;
    public static final int END = 0, FILE = 1, DIRECTORY = 2, NOT_DIRECTORY = -1;
    public static final int MAX_IO = 1024 * 1024;
    private final File root;
    private final File systemRoot;
    private FileChannel channel;
    private boolean append;

    // The filesystem core can be exercised in host tests without root or an Android runtime.
    RootFileWorker(File storageRoot) throws IOException {
        this(storageRoot, null);
    }

    RootFileWorker(File storageRoot, File systemRoot) throws IOException {
        root = storageRoot.getCanonicalFile();
        if (!root.isDirectory()) throw new IOException("Shared storage is unavailable");
        this.systemRoot = systemRoot == null ? null : systemRoot.getCanonicalFile();
    }

    private static File storageRoot(String path) throws IOException {
        if (!path.matches("/storage/emulated/[0-9]+")) throw new IOException("Invalid storage root");
        return new File(path);
    }

    public static void main(String[] args) throws IOException {
        DataInputStream in = new DataInputStream(new BufferedInputStream(System.in));
        DataOutputStream out = new DataOutputStream(new BufferedOutputStream(System.out));
        RootFileWorker worker;
        out.writeInt(MAGIC);
        out.writeInt(VERSION);
        try {
            if (args.length < 1 || args.length > 2) throw new IOException("Missing storage root");
            boolean browseSystem = args.length == 2 && "browse".equals(args[1])
                    && android.os.Process.myUid() == 0;
            worker = new RootFileWorker(storageRoot(args[0]), browseSystem ? new File("/") : null);
            out.writeBoolean(true);
            out.writeUTF(worker.root.getPath());
            out.writeBoolean(browseSystem);
        } catch (Exception error) {
            out.writeBoolean(false);
            out.writeUTF(message(error));
            out.flush();
            return;
        }
        out.flush();
        try {
            while (true) {
                int operation;
                try { operation = in.readInt(); } catch (EOFException end) { return; }
                if (operation == CLOSE) return;
                try { worker.handle(operation, in, out); }
                catch (Exception error) { out.writeBoolean(false); out.writeUTF(message(error)); }
                out.flush();
            }
        } finally {
            worker.close();
        }
    }

    void handle(int op, DataInputStream in, DataOutputStream out) throws IOException {
        switch (op) {
            case LIST:
            case LIST_SYSTEM: {
                String id = in.readUTF();
                File base = op == LIST_SYSTEM ? systemRoot : root;
                if (base == null) throw new IOException("System browsing is unavailable");
                list(checked(base, id, true), op == LIST_SYSTEM, out);
                break;
            }
            case STAT: {
                File file = checked(in.readUTF(), true);
                out.writeBoolean(true); entry(out, file); break;
            }
            case CREATE: {
                String parentId = in.readUTF(), name = in.readUTF();
                boolean directory = in.readBoolean();
                File parent = checked(parentId, true);
                if (!parent.isDirectory()) throw new IOException("Parent is not a folder");
                File created = unique(parent, name);
                if (!(directory ? created.mkdir() : created.createNewFile())) {
                    throw new IOException("Could not create document");
                }
                out.writeBoolean(true); entry(out, created); break;
            }
            case RENAME: {
                File source = checked(in.readUTF(), true);
                String name = in.readUTF();
                if (source.equals(root)) throw new IOException("Cannot rename storage root");
                checkName(name);
                File target = checked(relative(new File(source.getParentFile(), name)), false);
                if (!target.equals(source)) Files.move(source.toPath(), target.toPath());
                out.writeBoolean(true); entry(out, target); break;
            }
            case DELETE: {
                File file = checked(in.readUTF(), true);
                if (file.equals(root)) throw new IOException("Cannot delete storage root");
                delete(file);
                out.writeBoolean(true); break;
            }
            case OPEN: {
                File file = checked(in.readUTF(), true);
                String mode = in.readUTF();
                if (file.isDirectory()) throw new IOException("Cannot open a folder as a file");
                if (!mode.matches("r|w|wt|wa|rw|rwt")) throw new IOException("Unsupported file mode");
                if (channel != null) throw new IOException("File already open");
                boolean write = !mode.equals("r");
                if (write && mode.startsWith("rw")) {
                    channel = FileChannel.open(file.toPath(), StandardOpenOption.READ,
                            StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
                } else {
                    channel = FileChannel.open(file.toPath(),
                            write ? StandardOpenOption.WRITE : StandardOpenOption.READ,
                            LinkOption.NOFOLLOW_LINKS);
                }
                append = mode.equals("wa");
                if (mode.equals("w") || mode.equals("wt") || mode.equals("rwt")) channel.truncate(0);
                out.writeBoolean(true); break;
            }
            case READ: {
                long offset = in.readLong(); int size = in.readInt();
                checkIo(offset, size);
                byte[] data = new byte[size];
                int count = Math.max(0, file().read(ByteBuffer.wrap(data), offset));
                out.writeBoolean(true); out.writeInt(count); out.write(data, 0, count); break;
            }
            case WRITE: {
                long offset = in.readLong(); int size = in.readInt();
                checkIo(offset, size);
                byte[] data = new byte[size]; in.readFully(data);
                ByteBuffer buffer = ByteBuffer.wrap(data);
                long position = append ? file().size() : offset;
                while (buffer.hasRemaining()) {
                    int written = file().write(buffer, position);
                    if (written <= 0) throw new IOException("File write made no progress");
                    position += written;
                }
                out.writeBoolean(true); out.writeInt(size); break;
            }
            case SIZE: { long size = file().size(); out.writeBoolean(true); out.writeLong(size); break; }
            case SYNC: { file().force(true); out.writeBoolean(true); break; }
            default: throw new IOException("Unsupported file operation");
        }
    }

    private void list(File folder, boolean readOnly, DataOutputStream out) throws IOException {
        if (!folder.isDirectory()) {
            // A picker initial URI can point at a file. No separate STAT is needed.
            out.writeBoolean(true); out.writeInt(NOT_DIRECTORY); return;
        }
        String[] names = folder.list();
        if (names == null) throw new IOException("Cannot list this folder");
        if (names.length > 100000) throw new IOException("Too many entries in this folder");
        // The UI can append to its folder and file sections without re-sorting either one.
        Arrays.sort(names, String.CASE_INSENSITIVE_ORDER);
        out.writeBoolean(true);
        Path parent = folder.toPath();
        int sent = 0;
        for (String name : names) {
            Path child = parent.resolve(name);
            BasicFileAttributes info;
            try {
                // The parent was checked once. Never follow a child link.
                info = Files.readAttributes(child, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            } catch (IOException unavailable) {
                continue; // A disappearing or inaccessible entry must not lose the whole folder.
            }
            if (!info.isDirectory() && !info.isRegularFile()) continue;
            out.writeInt(info.isDirectory() ? DIRECTORY : FILE);
            out.writeUTF(name);
            out.writeLong(info.isDirectory() ? 0 : info.size());
            out.writeLong(info.lastModifiedTime().toMillis());
            out.writeBoolean(!readOnly && Files.isWritable(child));
            if (++sent == 8) out.flush(); // Let the watch draw the first screen immediately.
        }
        out.writeInt(END);
    }

    private FileChannel file() throws IOException {
        if (channel == null) throw new IOException("No open file");
        return channel;
    }

    private static void checkIo(long offset, int size) throws IOException {
        if (offset < 0 || size < 0 || size > MAX_IO || offset > Long.MAX_VALUE - size) {
            throw new IOException("Invalid I/O range");
        }
    }

    private File checked(String id, boolean exists) throws IOException {
        return checked(root, id, exists);
    }

    private static File checked(File base, String id, boolean exists) throws IOException {
        if (id.startsWith("/") || id.indexOf('\0') >= 0) throw new IOException("Invalid document path");
        File cursor = base;
        if (!id.isEmpty()) for (String part : id.split("/", -1)) {
            if (part.isEmpty() || part.equals(".") || part.equals("..")) {
                throw new IOException("Invalid document path");
            }
            cursor = new File(cursor, part);
            if (Files.isSymbolicLink(cursor.toPath())) throw new IOException("Symbolic links are unsupported");
        }
        File file = cursor.getCanonicalFile();
        if (!file.toPath().startsWith(base.toPath())) {
            throw new IOException("Document is outside storage");
        }
        if (exists && !file.exists()) throw new FileNotFoundException("Document no longer exists");
        return file;
    }

    private String relative(File file) throws IOException {
        String path = file.getAbsolutePath();
        if (path.equals(root.getPath())) return "";
        if (!path.startsWith(root.getPath() + File.separator)) throw new IOException("Invalid document path");
        return path.substring(root.getPath().length() + 1).replace(File.separatorChar, '/');
    }

    private void entry(DataOutputStream out, File file) throws IOException {
        out.writeUTF(relative(file)); out.writeUTF(file.getName());
        out.writeBoolean(file.isDirectory()); out.writeLong(file.isDirectory() ? 0 : file.length());
        out.writeLong(file.lastModified()); out.writeBoolean(file.canWrite());
    }

    private static void checkName(String name) throws IOException {
        if (name.isEmpty() || name.equals(".") || name.equals("..") || name.indexOf('/') >= 0
                || name.indexOf('\\') >= 0 || name.indexOf('\0') >= 0
                || name.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 240) {
            throw new IOException("Invalid document name");
        }
    }

    private File unique(File parent, String name) throws IOException {
        checkName(name);
        int dot = name.lastIndexOf('.');
        String stem = dot > 0 ? name.substring(0, dot) : name;
        String extension = dot > 0 ? name.substring(dot) : "";
        for (int number = 0; number < 1000; number++) {
            File candidate = checked(relative(new File(parent,
                    number == 0 ? name : stem + " (" + number + ")" + extension)), false);
            if (!candidate.exists()) return candidate;
        }
        throw new IOException("Too many documents with the same name");
    }

    private void delete(File file) throws IOException {
        File checked = checked(relative(file), true);
        if (checked.isDirectory()) {
            File[] children = checked.listFiles();
            if (children == null) throw new IOException("Cannot list this folder");
            for (File child : children) delete(child);
        }
        if (!checked.delete()) throw new IOException("Could not delete document");
    }

    private static String message(Exception error) {
        String text = error.getMessage();
        return text == null ? error.getClass().getSimpleName() : text.substring(0, Math.min(2000, text.length()));
    }

    @Override public void close() throws IOException {
        if (channel != null) channel.close();
    }
}
