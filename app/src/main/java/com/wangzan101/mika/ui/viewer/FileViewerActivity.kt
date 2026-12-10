// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.ui.viewer

import com.wangzan101.mika.R
import com.wangzan101.mika.i18n.tr
import com.wangzan101.mika.i18n.AppLanguage
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.wangzan101.mika.ui.theme.MikaTheme
import com.wangzan101.mika.ui.theme.animationsOff
import com.wangzan101.mika.ui.theme.systemBarsFor

/**
 * In-app file viewer page: web pages, Markdown, PDF, images and text files are viewed right here, without looking for another app.
 * It is an Activity of its own, so besides the file cards in conversations, other places (the floating capsule, notifications) can open it with [FileViewer.open] too.
 */
class FileViewerActivity : ComponentActivity() {
    // On Android 12 and earlier, apply the language chosen in the app; from 13 the system applies it
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLanguage.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val uri = intent.data
        if (uri == null) { finish(); return }
        val name = intent.getStringExtra(EXTRA_NAME) ?: uri.lastPathSegment.orEmpty()
        val kind = FileViewer.kindOf(this, uri, name)
        setContent {
            val dark = com.wangzan101.mika.ui.theme.appearanceDark()
            androidx.compose.runtime.LaunchedEffect(dark) { systemBarsFor(dark) }
            MikaTheme(dark = dark, reduceMotion = animationsOff(this)) {
                com.wangzan101.mika.ui.AdaptiveWindow {
                    FileViewerScreen(uri, name, kind, onBack = ::finish)
                }
            }
        }
    }

    companion object {
        const val EXTRA_NAME = "name"
    }
}

/** Entry point for opening files: what can be viewed in the app goes to [FileViewerActivity], the rest is handed to an app on the system that can open it. */
object FileViewer {
    fun kindOf(context: Context, uri: Uri, name: String): ViewerKind? =
        ViewerKinds.of(runCatching { context.contentResolver.getType(uri) }.getOrNull(), name)

    fun open(context: Context, uri: Uri, name: String) {
        if (kindOf(context, uri, name) == null) { openElsewhere(context, uri, name); return }
        val intent = Intent(context, FileViewerActivity::class.java).setData(uri).putExtra(FileViewerActivity.EXTRA_NAME, name)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }

    /** Open with another app: the system chooser, with a short message when no app can open it. */
    fun openElsewhere(context: Context, uri: Uri, name: String) {
        val intent = Intent(Intent.ACTION_VIEW).setDataAndType(uri, mimeOf(context, uri))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        start(context, Intent.createChooser(intent, name), tr(R.string.viewer_no_open_app))
    }

    /** Share: send the file to another app (with a read grant). [exclude] are targets not listed in the share sheet (such as entry points Mika itself can't receive). */
    fun share(context: Context, uri: Uri, name: String, exclude: List<ComponentName> = emptyList()) {
        val intent = Intent(Intent.ACTION_SEND).setType(mimeOf(context, uri)).putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val chooser = Intent.createChooser(intent, name)
        if (exclude.isNotEmpty()) chooser.putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, exclude.toTypedArray())
        start(context, chooser, tr(R.string.viewer_no_share_app))
    }

    private fun mimeOf(context: Context, uri: Uri): String =
        runCatching { context.contentResolver.getType(uri) }.getOrNull() ?: "*/*"

    private fun start(context: Context, chooser: Intent, failure: String) {
        try {
            context.startActivity(chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(context, failure, Toast.LENGTH_SHORT).show()
        }
    }
}
