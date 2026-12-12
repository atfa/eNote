package io.github.atfa.lazytype;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.SystemClock;
import android.provider.DocumentsContract;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.HashMap;
import java.util.Map;

/**
 * Read-only view of a folder the user granted through ACTION_OPEN_DOCUMENT_TREE.
 * Both model importers read the same way; nothing is written outside the app's private directory.
 *
 * 2026-12-12 起导入改成指路式：{@link #path()} 把选择器给的 tree URI 换回真实文件系统路径
 * （仅限主存储可见的位置，app 持有 MANAGE_EXTERNAL_STORAGE，按路径直读）；导入不再复制文件，
 * 只存路径。{@link #files()}/{@link #copy} 留给仍需列举/拷贝的调用方（个人词典等）。
 */
final class DocumentFolder {
    interface Progress { void update(String name, long copied); }

    private final ContentResolver resolver;
    private final Uri tree;

    private DocumentFolder(ContentResolver resolver, Uri tree) {
        this.resolver = resolver;
        this.tree = tree;
    }

    static DocumentFolder of(Context context, Uri tree) {
        return new DocumentFolder(context.getContentResolver(), tree);
    }

    /**
     * 选择器选中的目录对应的真实路径。只有主存储（Download 等）内的选择器给得出；
     * 其它 provider（如 SAF 云端）返回 null，调用方据此提示「放到 Download 里再导」。
     */
    File path() {
        String treeId = DocumentsContract.getTreeDocumentId(tree);
        if (treeId == null || !treeId.startsWith("primary:")) return null;
        String rel;
        try {
            rel = java.net.URLDecoder.decode(treeId.substring("primary:".length()), "UTF-8");
        } catch (java.io.UnsupportedEncodingException e) {
            rel = treeId.substring("primary:".length());
        }
        if (rel.isEmpty()) return android.os.Environment.getExternalStorageDirectory();
        return new File(android.os.Environment.getExternalStorageDirectory(), rel);
    }

    /** Every direct child of the picked folder, keyed by display name. */
    Map<String, Uri> files() throws IOException {
        Map<String, Uri> result = new HashMap<>();
        String treeId = DocumentsContract.getTreeDocumentId(tree);
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, treeId);
        try (Cursor cursor = resolver.query(children, new String[]{
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME}, null, null, null)) {
            if (cursor == null) throw new IOException("no children");
            int idColumn = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID);
            int nameColumn = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME);
            while (idColumn >= 0 && nameColumn >= 0 && cursor.moveToNext()) {
                result.put(cursor.getString(nameColumn),
                        DocumentsContract.buildDocumentUriUsingTree(tree, cursor.getString(idColumn)));
            }
        }
        return result;
    }

    boolean copy(Uri source, File target, Progress progress) {
        byte[] buffer = new byte[1 << 20];
        try (InputStream in = resolver.openInputStream(source);
             OutputStream out = new FileOutputStream(target)) {
            if (in == null) return false;
            long done = 0, last = 0;
            int read;
            while ((read = in.read(buffer)) > 0) {
                out.write(buffer, 0, read);
                done += read;
                long now = SystemClock.elapsedRealtime();
                // A 470 MB copy must not post a UI message per megabyte.
                if (progress != null && now - last > 300) {
                    progress.update(target.getName(), done);
                    last = now;
                }
            }
            if (progress != null) progress.update(target.getName(), done);
            return target.length() > 0;
        } catch (IOException | SecurityException | IllegalStateException e) {
            return false;
        }
    }
}
