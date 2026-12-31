package com.cookiegames.smartcookie.browser

import com.cookiegames.smartcookie.ssl.SslState
import android.view.View
import androidx.annotation.StringRes

interface BrowserView {

    /**
     * Asked before the app itself starts a navigation on the user's behalf: a menu entry, a
     * tab opened from a link. Returns true when the navigation was refused and a reason was
     * shown instead, so the caller must not open anything.
     */
    fun refuseAppNavigation(url: String, onProceed: (String) -> Unit): Boolean = false

    fun setTabView(view: View)

    fun removeTabView()

    fun updateUrl(url: String?, isLoading: Boolean)

    fun updateProgress(progress: Int)

    fun updateTabNumber(number: Int)

    fun updateSslState(sslState: SslState)

    fun closeBrowser()

    fun closeActivity()

    fun showBlockedLocalFileDialog(onPositiveClick: () -> Unit)

    fun showSnackbar(@StringRes resource: Int)

    fun setForwardButtonEnabled(enabled: Boolean)

    fun setBackButtonEnabled(enabled: Boolean)

    fun notifyTabViewRemoved(position: Int)

    fun notifyTabViewAdded()

    fun notifyTabViewChanged(position: Int)

    fun notifyTabViewInitialized()

}
