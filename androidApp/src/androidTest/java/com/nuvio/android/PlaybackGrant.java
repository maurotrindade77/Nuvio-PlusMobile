package com.nuvio.android;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.provider.DocumentsContract;

/** The separate instrumentation APK cannot use Kotlin from the target's classloader. */
public final class PlaybackGrant extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        Uri video = DocumentsContract.buildDocumentUri("com.nuvio.fixture.documents", "clip");
        if ("fixture.grant".equals(intent.getAction())) {
            context.grantUriPermission("com.nuviodebug.com", video, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } else {
            context.revokeUriPermission(video, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        }
        setResultCode(42);
    }
}
