/*
 * Copyright 2014 A.C.R. Development
 */
package com.cookiegames.smartcookie.download

import android.Manifest
import android.app.Activity
import android.app.Dialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.DialogInterface
import android.os.Build
import android.text.format.Formatter
import android.view.View
import android.webkit.DownloadListener
import android.widget.CheckBox
import android.widget.Toast
import androidx.core.content.ContextCompat.getSystemService
import com.cookiegames.smartcookie.permissions.PermissionsManager
import com.cookiegames.smartcookie.permissions.PermissionsResultAction
import com.cookiegames.smartcookie.R
import com.cookiegames.smartcookie.database.downloads.DownloadsRepository
import com.cookiegames.smartcookie.di.injector
import com.cookiegames.smartcookie.dialog.BrowserDialog.setDialogSize
import com.cookiegames.smartcookie.log.Logger
import com.cookiegames.smartcookie.preference.UserPreferences
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import javax.inject.Inject

class LightningDownloadListener(
    context: Activity,
    private val isPrivateTab: Boolean = false,
) : DownloadListener {
    private val mActivity: Activity

    @JvmField
    @Inject
    var userPreferences: UserPreferences? = null

    @JvmField
    @Inject
    var downloadHandler: DownloadHandler? = null

    @JvmField
    @Inject
    var downloadsRepository: DownloadsRepository? = null

    @JvmField
    @Inject
    var logger: Logger? = null

    override fun onDownloadStart(url: String, userAgent: String,
                                 contentDisposition: String, mimetype: String, contentLength: Long) {
        // The gate runs before the first byte. A download is a way to fetch a host, so it is
        // judged like a navigation: a host the policy closes cannot be pulled down by asking for
        // the file instead of the page, and a host that needs the password goes through the same
        // page rather than past it.
        if (!downloadAllowed(url)) {
            Toast.makeText(
                mActivity,
                mActivity.resources.getString(R.string.download_blocked),
                Toast.LENGTH_LONG
            ).show()
            return
        }
        val fileName = com.safeweb.browser.download.DownloadNames.decode(
            DownloadHandler.getFileNameFromURL(url, contentDisposition, mimetype)
        )
        val downloadSize: String = if (contentLength > 0) {
            Formatter.formatFileSize(mActivity, contentLength)
        } else {
            mActivity.getString(R.string.unknown_size)
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            triggerDownload(url, userAgent, contentDisposition, mimetype, downloadSize, fileName)
        } else {
            PermissionsManager.instance.requestPermissionsIfNecessaryForResult(mActivity,
                arrayOf(
                    Manifest.permission.READ_EXTERNAL_STORAGE,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE
                ),
                object : PermissionsResultAction() {
                    override fun onGranted() {
                        triggerDownload(url, userAgent, contentDisposition, mimetype, downloadSize, fileName)
                    }

                    override fun onDenied(permission: String) {
                        //TODO show message
                        logger!!.log(TAG, "Permission denied: $permission")
                    }
                })
        }
    }

    /**
     * Whether the policy lets this host be fetched at all. It uses the same table decision the
     * browser uses for a navigation, so every hard class and every host on no list is refused
     * here too. The password page is not reachable from this path, which is the point: a
     * download cannot become the way around it.
     */
    private fun downloadAllowed(url: String): Boolean {
        val host = runCatching { android.net.Uri.parse(url).host }.getOrNull()
            ?.lowercase()?.trimEnd('.') ?: return false
        val state = com.safeweb.browser.policy.DomainPolicy.state(mActivity)
        val policy = (state as? com.safeweb.browser.policy.DomainPolicy.PolicyState.Ready)?.policy
            ?: return false
        val lock = com.safeweb.browser.policy.LockState.get(mActivity)
        if (lock.isPermanentlyBlocked(host)) return false
        return policy.navigationDecision(host, lock.isAllowed(host)) ==
            com.safeweb.browser.policy.NavBlockReason.NONE
    }

    private fun triggerDownload(url: String, userAgent: String, contentDisposition: String, mimetype: String, downloadSize: String, fileName: String) {
        // SafeWeb: the finished-download notification is a notification, and Android 13 drops
        // every one of them for an app that never asked. Asked here, when it is about to matter.
        runCatching {
            com.safeweb.browser.download.ResumableDownloader.askForNotificationPermission(mActivity)
        }
        val checkBoxView = View.inflate(mActivity, R.layout.download_dialog, null)
        val checkBox = checkBoxView.findViewById<View>(R.id.checkbox) as CheckBox
        checkBox.setOnCheckedChangeListener { buttonView, isChecked ->
            userPreferences!!.showDownloadConfirmation = !isChecked
        }
        checkBox.text = mActivity.resources.getString(R.string.dont_ask_again)

        val dialogClickListener =
            DialogInterface.OnClickListener { dialog: DialogInterface?, which: Int ->
                when (which) {
                    // Our own downloader, so the transfer can resume: the partial file and its
                    // validators are kept on disk and the rest is asked for with a Range request.
                    DialogInterface.BUTTON_POSITIVE ->
                        com.safeweb.browser.download.ResumableDownloader.start(
                            mActivity, url, userAgent, mimetype, fileName
                        )

                    DialogInterface.BUTTON_NEUTRAL -> {
                        val clipboard = getSystemService(
                            mActivity,
                            ClipboardManager::class.java
                        )
                        clipboard?.setPrimaryClip(ClipData.newPlainText("", url))
                        Toast.makeText(
                            mActivity,
                            mActivity.resources.getString(R.string.message_text_copied),
                            Toast.LENGTH_SHORT
                        ).show()
                    }

                    DialogInterface.BUTTON_NEGATIVE -> {
                    }
                }
            }

        // A private download always asks, whatever the confirmation setting says, and
        // says what survives the session: the file, its Downloads entry and its
        // notification are outside private mode by nature, and he should hear that
        // before the transfer, not discover it after. There is no copy-link button in
        // private either — the clipboard is shared storage too — and no "don't ask
        // again" that could silence the warning for the next private download.
        if (isPrivateTab) {
            checkBox.visibility = View.GONE
        }
        if (isPrivateTab || userPreferences!!.showDownloadConfirmation) {
            val builder = MaterialAlertDialogBuilder(mActivity) // dialog
            val message = if (isPrivateTab) {
                mActivity.getString(R.string.dialog_download, downloadSize) + "\n\n" +
                    mActivity.getString(R.string.private_download_warning)
            } else {
                mActivity.getString(R.string.dialog_download, downloadSize)
            }
            builder.setTitle(fileName)
                .setMessage(message)
                .setView(checkBoxView)
                .setPositiveButton(
                    mActivity.resources.getString(R.string.action_download),
                    dialogClickListener
                )
                .setNegativeButton(
                    mActivity.resources.getString(R.string.action_cancel),
                    dialogClickListener
                )
            if (!isPrivateTab) {
                builder.setNeutralButton(
                    R.string.action_copy,
                    dialogClickListener
                )
            }
            val dialog: Dialog = builder.show()
            setDialogSize(mActivity, dialog)
            logger!!.log(TAG, "Downloading: $fileName")
        } else {
            Toast.makeText(
                mActivity,
                mActivity.resources.getString(R.string.download_pending),
                Toast.LENGTH_LONG
            ).show()
            // SafeWeb: with the confirmation turned off the download still goes through our own
            // downloader. The system DownloadManager wrote nothing the screen could read, which
            // is why downloads he made after the first three never showed up in the list.
            com.safeweb.browser.download.ResumableDownloader.start(
                mActivity, url, userAgent, mimetype, fileName
            )
        }
    }

    companion object {
        private const val TAG = "LightningDownloader"
    }

    init {
        context.injector.inject(this)
        mActivity = context
    }
}