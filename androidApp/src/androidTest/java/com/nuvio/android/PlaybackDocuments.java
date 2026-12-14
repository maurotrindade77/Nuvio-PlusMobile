package com.nuvio.android;

import android.database.MatrixCursor;
import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract.Document;
import android.provider.DocumentsContract.Root;
import android.provider.DocumentsProvider;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;

/** Android test APK only. No caller-defined file paths or write access. */
public final class PlaybackDocuments extends DocumentsProvider {
    @Override public boolean onCreate() { return true; }
    @Override public MatrixCursor queryRoots(String[] columns) {
        return new MatrixCursor(columns != null ? columns : new String[]{Root.COLUMN_ROOT_ID});
    }
    @Override public MatrixCursor queryChildDocuments(String parent, String[] columns, String order) {
        return new MatrixCursor(columns != null ? columns : new String[]{Document.COLUMN_DOCUMENT_ID});
    }
    @Override public MatrixCursor queryDocument(String id, String[] columns) {
        MatrixCursor cursor = new MatrixCursor(columns != null ? columns :
            new String[]{Document.COLUMN_DOCUMENT_ID, Document.COLUMN_MIME_TYPE});
        if ("clip".equals(id)) {
            cursor.newRow().add(Document.COLUMN_DOCUMENT_ID, id).add(Document.COLUMN_MIME_TYPE, "video/mp4");
        }
        return cursor;
    }
    @Override public ParcelFileDescriptor openDocument(String id, String mode, CancellationSignal signal)
            throws FileNotFoundException {
        if (!"clip".equals(id) || !"r".equals(mode)) throw new FileNotFoundException();
        File file = new File(getContext().getCacheDir(), "clip.mp4");
        try (InputStream in = getContext().getAssets().open("subtitles/video.mp4");
             FileOutputStream out = new FileOutputStream(file)) {
            in.transferTo(out);
        } catch (IOException e) {
            throw new FileNotFoundException("Test clip unavailable");
        }
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
    }
}
