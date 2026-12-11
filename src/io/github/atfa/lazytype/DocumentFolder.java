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
