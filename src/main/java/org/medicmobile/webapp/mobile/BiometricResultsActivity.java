package org.medicmobile.webapp.mobile;

import static org.medicmobile.webapp.mobile.MedicLog.trace;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import org.json.JSONObject;
import org.medicmobile.webapp.mobile.ChtExternalAppHandler.BiometricMatch;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Activity to display and select from biometric identification matches.
 *
 * This activity:
 * 1. Displays a list of matched patients from Simprints identification
 * 2. Shows patient name, age, sex, and match confidence
 * 3. Allows user to select a patient to view their profile
 * 4. Navigates back to main WebView showing selected patient's profile
 */
public class BiometricResultsActivity extends AppCompatActivity {

	public static final String EXTRA_MATCHES = "biometric_matches";
	public static final String EXTRA_SELECTED_GUID = "selected_guid";
	public static final int REQUEST_CODE = 1001;

	// Static reference to allow JavaScript callbacks
	private static BiometricResultsActivity instance;

	private RecyclerView recyclerView;
	private BiometricMatchAdapter adapter;
	private List<BiometricMatch> matches;
	private EmbeddedBrowserActivity browserActivity;

	@Override
	protected void onCreate(Bundle savedInstanceState) {
		super.onCreate(savedInstanceState);
		instance = this;

		// Get matches from intent
		matches = getIntent().getParcelableArrayListExtra(EXTRA_MATCHES);
		if (matches == null || matches.isEmpty()) {
			trace(this, "BiometricResultsActivity :: No matches provided, finishing");
			finish();
			return;
		}

		trace(this, "BiometricResultsActivity :: Displaying %d biometric matches", matches.size());

		// Get reference to browser activity via static method
		browserActivity = EmbeddedBrowserActivity.getInstance();

		// Set up UI
		setContentView(R.layout.activity_biometric_results);
		setTitle("Biometric Search Results");

		recyclerView = findViewById(R.id.biometric_matches_list);
		recyclerView.setLayoutManager(new LinearLayoutManager(this));

		adapter = new BiometricMatchAdapter(matches, this::onMatchSelected);
		recyclerView.setAdapter(adapter);

		// Query patient data for each match
		queryPatientDataForMatches();
	}

	@Override
	protected void onDestroy() {
		super.onDestroy();
		instance = null;
	}

	/**
	 * Query patient data from CHT database for all matches
	 */
	private void queryPatientDataForMatches() {
		if (browserActivity == null) {
			trace(this, "BiometricResultsActivity :: No browser activity reference, cannot query patients");
			return;
		}

		// First test if JavaScript execution works at all
		trace(this, "BiometricResultsActivity :: Testing JavaScript execution");
		browserActivity.evaluateJavascript("console.log('[BiometricResults] TEST - JavaScript is working');", false);

		// Build JavaScript to query all patients at once
		// Use newlines to ensure proper parsing
		StringBuilder jsBuilder = new StringBuilder();
		jsBuilder.append("(function() {\n");
		jsBuilder.append("  console.log('[BiometricResults] Starting patient data query');\n");
		jsBuilder.append("  const guids = ").append(buildGuidsArray()).append(";\n");
		jsBuilder.append("  console.log('[BiometricResults] GUIDs:', guids);\n");
		jsBuilder.append("  \n");
		jsBuilder.append("  if (!window.CHTCore) {\n");
		jsBuilder.append("    console.error('[BiometricResults] window.CHTCore not available');\n");
		jsBuilder.append("    return;\n");
		jsBuilder.append("  }\n");
		jsBuilder.append("  if (!window.CHTCore.DB) {\n");
		jsBuilder.append("    console.error('[BiometricResults] window.CHTCore.DB not available');\n");
		jsBuilder.append("    return;\n");
		jsBuilder.append("  }\n");
		jsBuilder.append("  \n");
		jsBuilder.append("  const db = window.CHTCore.DB;\n");
		jsBuilder.append("  console.log('[BiometricResults] DB available, querying contacts');\n");
		jsBuilder.append("  \n");
		jsBuilder.append("  guids.forEach(function(guid) {\n");
		jsBuilder.append("    console.log('[BiometricResults] Querying for GUID:', guid);\n");
		jsBuilder.append("    console.log('[BiometricResults] typeof db.get:', typeof db.get);\n");
		jsBuilder.append("    console.log('[BiometricResults] typeof db.allDocs:', typeof db.allDocs);\n");
		jsBuilder.append("    \n");
		jsBuilder.append("    // Use allDocs to get all documents, then filter\n");
		jsBuilder.append("    db.get().allDocs({\n");
		jsBuilder.append("      include_docs: true\n");
		jsBuilder.append("    })\n");
		jsBuilder.append("      .then(function(response) {\n");
		jsBuilder.append("        console.log('[BiometricResults] Query response rows:', response.rows.length);\n");
		jsBuilder.append("        const contact = response.rows.map(function(r) { return r.doc; }).find(function(c) { return c.simprints_subject_id === guid; });\n");
		jsBuilder.append("        if (contact) {\n");
		jsBuilder.append("          console.log('[BiometricResults] Found contact:', contact.name, 'for GUID:', guid);\n");
		jsBuilder.append("          window.AndroidBiometric.updatePatientData(guid, JSON.stringify({\n");
		jsBuilder.append("            _id: contact._id,\n");
		jsBuilder.append("            name: contact.name,\n");
		jsBuilder.append("            sex: contact.sex,\n");
		jsBuilder.append("            date_of_birth: contact.date_of_birth\n");
		jsBuilder.append("          }));\n");
		jsBuilder.append("        } else {\n");
		jsBuilder.append("          console.warn('[BiometricResults] No contact found with simprints_subject_id:', guid);\n");
		jsBuilder.append("        }\n");
		jsBuilder.append("      })\n");
		jsBuilder.append("      .catch(function(err) {\n");
		jsBuilder.append("        console.error('[BiometricResults] Query error for GUID:', guid, err);\n");
		jsBuilder.append("      });\n");
		jsBuilder.append("  });\n");
		jsBuilder.append("})();");

		String javascript = jsBuilder.toString();
		trace(this, "BiometricResultsActivity :: Executing JavaScript query for patient data");
		trace(this, "BiometricResultsActivity :: JavaScript length: %d chars", javascript.length());
		// Use evaluateJavascript() directly, not loadUrl() which has size/encoding limits
		browserActivity.evaluateJavascript(javascript, false);
	}

	/**
	 * Build JavaScript array of GUIDs
	 */
	private String buildGuidsArray() {
		StringBuilder sb = new StringBuilder("[");
		for (int i = 0; i < matches.size(); i++) {
			if (i > 0) sb.append(",");
			// Escape single quotes and backslashes in GUIDs
			String escapedGuid = matches.get(i).guid
				.replace("\\", "\\\\")
				.replace("'", "\\'");
			sb.append("'").append(escapedGuid).append("'");
		}
		sb.append("]");
		trace(this, "BiometricResultsActivity :: Built GUID array: %s", sb.toString());
		return sb.toString();
	}

	/**
	 * Called from JavaScript with patient data
	 * This method is exposed via JavascriptInterface in EmbeddedBrowserActivity
	 */
	@android.webkit.JavascriptInterface
	public static void updatePatientData(String guid, String patientDataJson) {
		if (instance != null) {
			instance.runOnUiThread(() -> {
				try {
					JSONObject patientData = new JSONObject(patientDataJson);
					instance.adapter.updatePatientData(guid, patientData);
				} catch (Exception e) {
					trace(instance, "BiometricResultsActivity :: Error updating patient data: %s", e.getMessage());
				}
			});
		}
	}

	/**
	 * Called when user selects a biometric match
	 */
	private void onMatchSelected(BiometricMatch match, String patientId) {
		trace(this, "BiometricResultsActivity :: Match selected: GUID=%s, PatientID=%s", match.guid, patientId);

		// Close this activity first to return to the WebView
		finish();

		// Then navigate via the browser activity after a short delay
		// to ensure the activity transition completes
		if (patientId != null && !patientId.isEmpty() && browserActivity != null) {
			new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> {
				trace(this, "BiometricResultsActivity :: Navigating to contact: %s", patientId);
				browserActivity.navigateToContact(patientId);
			}, 300); // 300ms delay to let activity finish
		}
	}

	/**
	 * RecyclerView adapter for biometric matches
	 */
	private static class BiometricMatchAdapter extends RecyclerView.Adapter<BiometricMatchAdapter.ViewHolder> {

		private final List<BiometricMatch> matches;
		private final Map<String, PatientData> patientDataMap = new HashMap<>();
		private final OnMatchSelectedListener listener;

		interface OnMatchSelectedListener {
			void onSelected(BiometricMatch match, String patientId);
		}

		BiometricMatchAdapter(List<BiometricMatch> matches, OnMatchSelectedListener listener) {
			this.matches = matches;
			this.listener = listener;
		}

		/**
		 * Update patient data for a specific GUID
		 */
		void updatePatientData(String guid, JSONObject patientData) {
			try {
				PatientData data = new PatientData(
					patientData.optString("_id", ""),
					patientData.optString("name", "Unknown Patient"),
					patientData.optString("sex", ""),
					patientData.optString("date_of_birth", "")
				);
				patientDataMap.put(guid, data);

				// Find and update the item
				for (int i = 0; i < matches.size(); i++) {
					if (matches.get(i).guid.equals(guid)) {
						notifyItemChanged(i);
						break;
					}
				}
			} catch (Exception e) {
				trace(null, "BiometricMatchAdapter :: Error updating patient data: %s", e.getMessage());
			}
		}

		@NonNull
		@Override
		public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
			View view = LayoutInflater.from(parent.getContext())
				.inflate(R.layout.item_biometric_match, parent, false);
			return new ViewHolder(view);
		}

		@Override
		public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
			BiometricMatch match = matches.get(position);
			PatientData patientData = patientDataMap.get(match.guid);
			holder.bind(match, patientData, listener);
		}

		@Override
		public int getItemCount() {
			return matches.size();
		}

		static class ViewHolder extends RecyclerView.ViewHolder {
			private final TextView matchNumberText;
			private final TextView patientNameText;
			private final TextView patientDetailsText;
			private final TextView confidenceText;

			ViewHolder(View itemView) {
				super(itemView);
				matchNumberText = itemView.findViewById(R.id.match_number);
				patientNameText = itemView.findViewById(R.id.patient_name);
				patientDetailsText = itemView.findViewById(R.id.patient_details);
				confidenceText = itemView.findViewById(R.id.confidence);
			}

			void bind(BiometricMatch match, PatientData patientData, OnMatchSelectedListener listener) {
				matchNumberText.setText(String.format("Match %d", match.matchNumber));

				if (patientData != null) {
					// Display resolved patient data
					patientNameText.setText(patientData.name);

					// Build details string with age and sex
					StringBuilder details = new StringBuilder();
					if (!patientData.sex.isEmpty()) {
						details.append(patientData.sex);
					}
					if (!patientData.dateOfBirth.isEmpty()) {
						try {
							// Calculate age from date of birth
							String[] parts = patientData.dateOfBirth.split("-");
							if (parts.length == 3) {
								int birthYear = Integer.parseInt(parts[0]);
								int currentYear = java.util.Calendar.getInstance().get(java.util.Calendar.YEAR);
								int age = currentYear - birthYear;
								if (details.length() > 0) details.append(", ");
								details.append(age).append(" years");
							}
						} catch (Exception e) {
							// Ignore age calculation errors
						}
					}
					patientDetailsText.setText(details.length() > 0 ? details.toString() : "Patient found");
				} else {
					// Still loading
					patientNameText.setText("Loading patient...");
					patientDetailsText.setText(String.format("GUID: %s...", match.guid.substring(0, Math.min(16, match.guid.length()))));
				}

				confidenceText.setText(String.format("%s (%d%%)", match.tier, match.confidence));

				itemView.setOnClickListener(v -> {
					String patientId = patientData != null ? patientData.id : null;
					listener.onSelected(match, patientId);
				});
			}
		}
	}

	/**
	 * Simple data class to hold patient information
	 */
	private static class PatientData {
		final String id;
		final String name;
		final String sex;
		final String dateOfBirth;

		PatientData(String id, String name, String sex, String dateOfBirth) {
			this.id = id;
			this.name = name;
			this.sex = sex;
			this.dateOfBirth = dateOfBirth;
		}
	}
}
