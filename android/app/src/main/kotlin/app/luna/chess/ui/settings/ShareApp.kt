package app.luna.chess.ui.settings

import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import app.luna.chess.Store
import java.io.File

private const val APK_TYPE = "application/vnd.android.package-archive"

/** False for a Play installation: its APK is split, and the base part alone does not install. */
fun canShareApp(context: Context): Boolean = context.applicationInfo.splitSourceDirs.isNullOrEmpty()

/** For a Play installation: a link to its page there. */
fun shareLinkIntent(): Intent = Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "Knightly, chess that learns from you: ${Store.LISTING}"), "Share Knightly")

/** The share sheet's intent with the APK this app was installed from, named like Luna-0.3.2.apk. */
fun shareAppIntent(context: Context): Intent {
    val version = context.packageManager.getPackageInfo(context.packageName, 0).versionName
    val name = "Knightly-$version.apk"
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.share", File(context.applicationInfo.sourceDir), name)
    val send = Intent(Intent.ACTION_SEND).setType(APK_TYPE).putExtra(Intent.EXTRA_STREAM, uri).putExtra(Intent.EXTRA_TITLE, name)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    send.clipData = ClipData.newRawUri(name, uri)
    return Intent.createChooser(send, "Share Knightly").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
}
