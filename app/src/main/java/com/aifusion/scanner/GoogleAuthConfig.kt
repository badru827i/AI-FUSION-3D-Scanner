package com.aifusion.scanner

import android.content.Context
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth

/**
 * Firebase configuration is supplied through local.properties or CI environment
 * variables. No API keys or OAuth client IDs are committed to source control.
 */
object GoogleAuthConfig {
    fun isConfigured(): Boolean =
        BuildConfig.FIREBASE_API_KEY.isNotBlank() &&
        BuildConfig.FIREBASE_APP_ID.isNotBlank() &&
        BuildConfig.FIREBASE_PROJECT_ID.isNotBlank() &&
        BuildConfig.FIREBASE_SENDER_ID.isNotBlank() &&
        BuildConfig.GOOGLE_WEB_CLIENT_ID.isNotBlank()

    fun auth(context: Context): FirebaseAuth {
        check(isConfigured()) {
            "Google Login belum dikonfigurasi. Lengkapkan nilai Firebase dan Google OAuth dalam local.properties."
        }
        val app = FirebaseApp.getApps(context).firstOrNull()
            ?: FirebaseApp.initializeApp(
                context,
                FirebaseOptions.Builder()
                    .setApiKey(BuildConfig.FIREBASE_API_KEY)
                    .setApplicationId(BuildConfig.FIREBASE_APP_ID)
                    .setProjectId(BuildConfig.FIREBASE_PROJECT_ID)
                    .setGcmSenderId(BuildConfig.FIREBASE_SENDER_ID)
                    .build()
            )
        return FirebaseAuth.getInstance(app)
    }
}
