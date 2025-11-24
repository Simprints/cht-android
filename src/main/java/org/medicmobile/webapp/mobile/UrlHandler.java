package org.medicmobile.webapp.mobile;

import static org.medicmobile.webapp.mobile.ConnectionUtils.connectionErrorToString;
import static org.medicmobile.webapp.mobile.ConnectionUtils.isConnectionError;
import static org.medicmobile.webapp.mobile.MedicLog.log;
import static org.medicmobile.webapp.mobile.MedicLog.trace;
import static org.medicmobile.webapp.mobile.Utils.isUrlRelated;
import static org.medicmobile.webapp.mobile.Utils.restartApp;

import android.annotation.TargetApi;
import android.content.Intent;
import android.graphics.Bitmap;
import android.net.Uri;
import android.webkit.CookieManager;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import androidx.browser.customtabs.CustomTabsIntent;

public class UrlHandler extends WebViewClient {
	EmbeddedBrowserActivity parentActivity;
	SettingsStore settings;
	private final String oidcRedirectUriQueryParam;

	public UrlHandler(EmbeddedBrowserActivity parentActivity, SettingsStore settings) {
		this.parentActivity = parentActivity;
		this.settings = settings;
		this.oidcRedirectUriQueryParam = "redirect_uri=" + Uri.encode(this.settings.getAppUrl() + "/medic/login/oidc");
	}

	@Override
	public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
		Uri uri = request.getUrl();
		if (isUrlRelated(this.settings.getAppUrl(), uri)) {
			// Load all related URLs in the WebView
			return false;
		}
		if (isOidcProviderUrl(uri)) {
			launchCustomTab(uri);
			return true;
		}

		// Let Android decide what to do with unrelated URLs
		// unrelated URLs include `tel:` and `sms:` uri schemes
		Intent i = new Intent(Intent.ACTION_VIEW, uri);
		view.getContext().startActivity(i);
		return true;
	}

	private void launchCustomTab(Uri uri) {
		CustomTabsIntent customTabsIntent = new CustomTabsIntent.Builder().build();
		customTabsIntent.launchUrl(this.parentActivity, uri);
	}

	/**
	 * Support OIDC login flow by allowing any URL that contains the current app_url as the redirect_uri.
	 */
	private boolean isOidcProviderUrl(Uri uriToTest) {
		if (uriToTest == null) {
			return false;
		}
		return uriToTest
			.toString()
			.contains(oidcRedirectUriQueryParam);
	}

	/**
	 * Support for SDK 21 and 22.
	 */
	@Override
	public void onReceivedError(WebView view, int errorCode, String description, String failingUrl) {
		logError(errorCode, description, failingUrl);

		if (!this.settings.isRootUrl(failingUrl)) {
			super.onReceivedError(view, errorCode, description, failingUrl);
			return;
		}

		processError(view, errorCode, description);
	}

	@TargetApi(23)
	@Override
	public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
		String failingUrl = request.getUrl().toString();
		String description = String.valueOf(error.getDescription());
		int code = error.getErrorCode();

		logError(code, description, failingUrl);

		if (!this.settings.isRootUrl(failingUrl)) {
			super.onReceivedError(view, request, error);
			return;
		}

		processError(view, code, description);
	}

	private void logError(int errorCode, String errorDescription, String failingUrl) {
		log(this, "onReceivedLoadError() :: url: %s, error code: %s, description: %s",
			failingUrl, errorCode, errorDescription);
	}

	private void processError(WebView view, int errorCode, String errorDescription) {
		if (isConnectionError(errorCode)) {
			startConnectionErrorActivity(view, errorCode, errorDescription);
			return;
		}

		this.parentActivity.evaluateJavascript(String.format(
			"const body = document.evaluate('/html/body', document).iterateNext();" +
				"if (body) {" +
				"  const content = document.createElement('div');" +
				"  content.innerHTML = '" +
				"<h1>Error loading page</h1>" +
				"<p>[%s] %s</p>" +
				"<button onclick=\"window.location.reload()\">Retry</button>" +
				"';" +
				"  body.appendChild(content);" +
				"}", errorCode, errorDescription), false);
	}

	private void startConnectionErrorActivity(WebView view, int errorCode, String errorDescription) {
		String connErrorInfo = connectionErrorToString(errorCode, errorDescription);
		Intent intent = new Intent(view.getContext(), ConnectionErrorActivity.class);
		intent.putExtra("connErrorInfo", connErrorInfo);

		if (this.parentActivity.isMigrationRunning()) {
			// Activity is not closable if the migration is running
			intent
				.putExtra("isClosable", false)
				.putExtra("backPressedMessage", this.parentActivity.getString(R.string.waitMigration));
		}

		this.parentActivity.startActivity(intent);
	}

	/**
	 *  Check how the migration process is going if it was started.
	 *  Because most of the cases after the XWalk -> WebView migration process ends
	 * 	the cookies are not available for unknowns reasons, making the webapp to
	 * 	redirect the user to the login page instead of the main page.
	 * 	If these conditions are met: migration running + /login page + no cookies,
	 * 	the app is restarted to refresh the WebView and prevent the user to
	 * 	login again.
	 */
	@Override public void onPageStarted(WebView view, String url, Bitmap favicon) {
		boolean isMigrationRunning = this.parentActivity.isMigrationRunning();
		trace(this, "onPageStarted() :: url: %s, isMigrationRunning: %s", url, isMigrationRunning);

		if (isMigrationRunning && url.contains("/login")) {
			this.parentActivity.setMigrationRunning(false);
			CookieManager cookieManager = CookieManager.getInstance();
			String cookie = cookieManager.getCookie(this.settings.getAppUrl());
			if (cookie == null) {
				log(this, "onPageStarted() :: Migration process in progress, and " +
					"cookies were not loaded, restarting ...");
				restartApp(view.getContext());
			}
			trace(this, "onPageStarted() :: Cookies loaded, skipping restart");
		}
	}

	@Override public void onPageFinished(WebView view, String url) {
		trace(this, "onPageFinished() :: url: %s", url);
		// Broadcast the event so if the connection error
		// activity is listening it will close
		Intent intent = new Intent("onPageFinished");
		intent.setPackage(this.parentActivity.getPackageName());
		this.parentActivity.sendBroadcast(intent);

		// Inject biometric search button
		injectBiometricButton(view);
	}

	private void injectBiometricButton(WebView view) {
		String js = "(function() {" +
			"  if (document.getElementById('biometric-search-button')) return;" +
			"  setTimeout(function() {" +
			"    if (window.location.hash.indexOf('contacts') === -1) return;" +
			"    var searchContainer = document.querySelector('.mm-search-bar-container');" +
			"    if (!searchContainer) return;" +
			"    var searchIcon = searchContainer.querySelector('.search-bar-left-icon');" +
			"    if (!searchIcon) return;" +
			"    var btn = document.createElement('div');" +
			"    btn.id = 'biometric-search-button';" +
			"    btn.className = 'search-bar-left-icon';" +
			"    btn.setAttribute('aria-label', 'Biometric Search');" +
			"    btn.title = 'Search by Biometrics';" +
			"    btn.style.cursor = 'pointer';" +
			"    btn.style.marginLeft = '8px';" +
			"    btn.innerHTML = '<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"20\" height=\"20\" viewBox=\"0 0 24 24\" fill=\"currentColor\"><path d=\"M17.81 4.47c-.08 0-.16-.02-.23-.06C15.66 3.42 14 3 12.01 3c-1.98 0-3.86.47-5.57 1.41-.24.13-.54.04-.68-.2-.13-.24-.04-.55.2-.68C7.82 2.52 9.86 2 12.01 2c2.13 0 3.99.47 6.03 1.52.25.13.34.43.21.67-.09.18-.26.28-.44.28zM3.5 9.72c-.1 0-.2-.03-.29-.09-.23-.16-.28-.47-.12-.7.99-1.4 2.25-2.5 3.75-3.27C9.98 4.04 14 4.03 17.15 5.65c1.5.77 2.76 1.86 3.75 3.25.16.22.11.54-.12.7-.23.16-.54.11-.7-.12-.9-1.26-2.04-2.25-3.39-2.94-2.87-1.47-6.54-1.47-9.4.01-1.36.7-2.5 1.7-3.4 2.96-.08.14-.23.21-.39.21zm6.25 12.07c-.13 0-.26-.05-.35-.15-.87-.87-1.34-1.43-2.01-2.64-.69-1.23-1.05-2.73-1.05-4.34 0-2.97 2.54-5.39 5.66-5.39s5.66 2.42 5.66 5.39c0 .28-.22.5-.5.5s-.5-.22-.5-.5c0-2.42-2.09-4.39-4.66-4.39-2.57 0-4.66 1.97-4.66 4.39 0 1.44.32 2.77.93 3.85.64 1.15 1.08 1.64 1.85 2.42.19.2.19.51 0 .71-.11.1-.24.15-.37.15zm7.17-1.85c-1.19 0-2.24-.3-3.1-.89-1.49-1.01-2.38-2.65-2.38-4.39 0-.28.22-.5.5-.5s.5.22.5.5c0 1.41.72 2.74 1.94 3.56.71.48 1.54.71 2.54.71.24 0 .64-.03 1.04-.1.27-.05.53.13.58.41.05.27-.13.53-.41.58-.57.11-1.07.12-1.21.12zM14.91 22c-.04 0-.09-.01-.13-.02-1.59-.44-2.63-1.03-3.72-2.1-1.4-1.39-2.17-3.24-2.17-5.22 0-1.62 1.38-2.94 3.08-2.94 1.7 0 3.08 1.32 3.08 2.94 0 1.07.93 1.94 2.08 1.94s2.08-.87 2.08-1.94c0-3.77-3.25-6.83-7.25-6.83-2.84 0-5.44 1.58-6.61 4.03-.39.81-.59 1.76-.59 2.8 0 .78.07 2.01.67 3.61.1.26-.03.55-.29.64-.26.1-.55-.04-.64-.29-.49-1.31-.73-2.61-.73-3.96 0-1.2.23-2.29.68-3.24 1.33-2.79 4.28-4.6 7.51-4.6 4.55 0 8.25 3.51 8.25 7.83 0 1.62-1.38 2.94-3.08 2.94s-3.08-1.32-3.08-2.94c0-1.07-.93-1.94-2.08-1.94s-2.08.87-2.08 1.94c0 1.71.66 3.31 1.87 4.51.95.94 1.86 1.46 3.27 1.85.27.07.42.35.35.61-.05.23-.26.38-.47.38z\"/></svg>';" +
			"    btn.onclick = function() {" +
			"      var userInfo = { userId: 'cht_user', facilityId: 'default-module' };" +
			"      try {" +
			"        if (window.CHTCore && window.CHTCore.Session) {" +
			"          var ctx = window.CHTCore.Session.userCtx();" +
			"          if (ctx) {" +
			"            userInfo.userId = ctx.name || 'cht_user';" +
			"            userInfo.facilityId = ctx.facility_id || 'default-module';" +
			"          }" +
			"        }" +
			"      } catch(e) {}" +
			"      var extras = {" +
			"        projectId: 'FYiJlxp0AOrzfTAEZSnb'," +
			"        userId: userInfo.userId," +
			"        moduleId: userInfo.facilityId," +
			"        versionCode: 20250102" +
			"      };" +
			"      if (window.medicmobile_android && window.medicmobile_android.launchExternalApp) {" +
			"        window.medicmobile_android.launchExternalApp(" +
			"          'com.simprints.id.IDENTIFY'," +
			"          null, null," +
			"          JSON.stringify(extras)," +
			"          null," +
			"          'com.simprints.id'," +
			"          null" +
			"        );" +
			"      } else {" +
			"        alert('Biometric search only available on Android');" +
			"      }" +
			"    };" +
			"    searchIcon.parentNode.appendChild(btn);" +
			"  }, 1000);" +
			"})();";

		parentActivity.evaluateJavascript(js, false);
	}
}
