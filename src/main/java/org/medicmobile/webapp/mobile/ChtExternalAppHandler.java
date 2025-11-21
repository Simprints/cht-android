package org.medicmobile.webapp.mobile;

import static android.Manifest.permission.READ_EXTERNAL_STORAGE;
import static android.app.Activity.RESULT_OK;
import static android.content.pm.PackageManager.PERMISSION_GRANTED;
import static org.medicmobile.webapp.mobile.EmbeddedBrowserActivity.RequestCode;
import static org.medicmobile.webapp.mobile.JavascriptUtils.safeFormat;
import static org.medicmobile.webapp.mobile.MedicLog.error;
import static org.medicmobile.webapp.mobile.MedicLog.trace;
import static org.medicmobile.webapp.mobile.MedicLog.warn;

import android.app.Activity;
import android.content.Intent;
import androidx.core.content.ContextCompat;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

public class ChtExternalAppHandler {

	private final Activity context;
	private Intent lastIntent;

	ChtExternalAppHandler(Activity context) {
		this.context = context;
	}

	String processResult(int resultCode, Intent intent) {
		if (resultCode != RESULT_OK) {
			String message = "ChtExternalAppHandler :: Bad result code: %s. The external app either: " +
					"explicitly returned this result, didn't return any result or crashed during the operation.";

			warn(this, message, resultCode);
			return safeFormat("console.error('" + message + "')", resultCode);
		}

		try {
			Optional<JSONObject> json = new ChtExternalApp
					.Response(intent, this.context)
					.getData();

			// NEW: Intercept Simprints IDENTIFY responses
			if (json.isPresent() && isSimprintsIdentification(json.get())) {
				List<BiometricMatch> matches = extractBiometricMatches(json.get());
				if (!matches.isEmpty()) {
					trace(this, "ChtExternalAppHandler :: Intercepting Simprints identification with %d matches", matches.size());
					launchBiometricResultsActivity(matches);
					return ""; // Don't send to WebView - will be handled by BiometricResultsActivity
				}
			}

			String data = json.map(JSONObject::toString).orElse(null);
			return makeJavaScript(data);

		} catch (Exception exception) {
			String message = "ChtExternalAppHandler :: Problem serialising the intent response.";
			error(exception, message);
			return safeFormat("console.error('" + message + "', %s)", exception);
		}
	}

	void startIntent(ChtExternalApp chtExternalApp) {
		Intent chtExternalAppIntent = chtExternalApp.createIntent();

		if (ContextCompat.checkSelfPermission(this.context, READ_EXTERNAL_STORAGE) != PERMISSION_GRANTED) {
			trace(this, "ChtExternalAppHandler :: Requesting storage permissions to process image files taken from external apps");
			this.lastIntent = chtExternalAppIntent; // Saving intent to start it when permission is granted.
			Intent requestStorageIntent = new Intent(this.context, RequestStoragePermissionActivity.class);
			requestStorageIntent.putExtra(
				RequestStoragePermissionActivity.TRIGGER_CLASS,
				ChtExternalAppHandler.class.getName()
			);
			this.context.startActivityForResult(requestStorageIntent, RequestCode.ACCESS_STORAGE_PERMISSION.getCode());
			return;
		}

		startActivity(chtExternalAppIntent);
	}

	void resumeActivity(int resultCode) {
		if (resultCode != RESULT_OK || this.lastIntent == null) {
			return;
		}

		startActivity(this.lastIntent);
		this.lastIntent = null; // Cleaning as we don't need it anymore.
	}

	//> PRIVATE

	private void startActivity(Intent intent) {
		try {
			trace(this, "ChtExternalAppHandler :: Starting activity %s %s", intent, intent.getExtras());
			this.context.startActivityForResult(intent, RequestCode.CHT_EXTERNAL_APP_ACTIVITY.getCode());

		} catch (Exception exception) {
			error(exception, "ChtExternalAppHandler :: Error when starting the activity %s %s", intent, intent.getExtras());
		}
	}

	private static String makeJavaScript(String data) {
		String javaScript = "try {" +
				"const api = window.CHTCore.AndroidApi;" +
				"if (api && api.v1 && api.v1.resolveCHTExternalAppResponse) {" +
				"  api.v1.resolveCHTExternalAppResponse(%s);" +
				"}" +
				"} catch (error) { " +
				"  console.error('ChtExternalAppHandler :: Error on sending intent response to CHT-Core webapp', error);" +
				"}";

		return safeFormat(javaScript, data);
	}

	/**
	 * Check if the response is from a Simprints identification workflow
	 */
	private boolean isSimprintsIdentification(JSONObject data) {
		try {
			// Check for Simprints identification response structure
			return data.has("identification") && data.has("sessionId");
		} catch (Exception e) {
			return false;
		}
	}

	/**
	 * Extract biometric matches (GUIDs + confidence) from Simprints response
	 */
	private List<BiometricMatch> extractBiometricMatches(JSONObject data) {
		List<BiometricMatch> matches = new ArrayList<>();
		try {
			String identificationStr = data.optString("identification", "");
			if (identificationStr.isEmpty()) {
				return matches;
			}

			// Parse the identification JSON array
			JSONArray identificationArray = new JSONArray(identificationStr);

			for (int i = 0; i < identificationArray.length() && i < 5; i++) {
				JSONObject match = identificationArray.getJSONObject(i);
				String guid = match.optString("guid", "");
				int confidence = match.optInt("confidence", 0);
				String tier = match.optString("tier", match.optString("confidenceBand", "UNKNOWN"));

				if (!guid.isEmpty()) {
					matches.add(new BiometricMatch(guid, confidence, tier, i + 1));
				}
			}
		} catch (Exception e) {
			error(e, "ChtExternalAppHandler :: Error extracting biometric matches");
		}
		return matches;
	}

	/**
	 * Launch the BiometricResultsActivity to display matches
	 */
	private void launchBiometricResultsActivity(List<BiometricMatch> matches) {
		Intent intent = new Intent(this.context, BiometricResultsActivity.class);
		intent.putParcelableArrayListExtra(BiometricResultsActivity.EXTRA_MATCHES,
			new ArrayList<>(matches));
		this.context.startActivity(intent);
	}

	/**
	 * Data class representing a biometric match
	 */
	public static class BiometricMatch implements android.os.Parcelable {
		public final String guid;
		public final int confidence;
		public final String tier;
		public final int matchNumber;

		public BiometricMatch(String guid, int confidence, String tier, int matchNumber) {
			this.guid = guid;
			this.confidence = confidence;
			this.tier = tier;
			this.matchNumber = matchNumber;
		}

		// Parcelable implementation
		protected BiometricMatch(android.os.Parcel in) {
			guid = in.readString();
			confidence = in.readInt();
			tier = in.readString();
			matchNumber = in.readInt();
		}

		@Override
		public void writeToParcel(android.os.Parcel dest, int flags) {
			dest.writeString(guid);
			dest.writeInt(confidence);
			dest.writeString(tier);
			dest.writeInt(matchNumber);
		}

		@Override
		public int describeContents() {
			return 0;
		}

		public static final Creator<BiometricMatch> CREATOR = new Creator<BiometricMatch>() {
			@Override
			public BiometricMatch createFromParcel(android.os.Parcel in) {
				return new BiometricMatch(in);
			}

			@Override
			public BiometricMatch[] newArray(int size) {
				return new BiometricMatch[size];
			}
		};
	}
}
