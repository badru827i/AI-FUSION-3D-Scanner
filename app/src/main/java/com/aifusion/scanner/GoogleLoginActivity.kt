package com.aifusion.scanner

import android.content.Intent
import android.os.Bundle
import android.widget.Button
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialException
import androidx.lifecycle.lifecycleScope
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.firebase.auth.GoogleAuthProvider
import kotlinx.coroutines.launch

class GoogleLoginActivity : ComponentActivity() {
    private lateinit var status: TextView
    private lateinit var loginButton: Button
    private lateinit var credentialManager: CredentialManager

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_google_login)

        status = findViewById(R.id.loginStatus)
        loginButton = findViewById(R.id.googleLoginButton)
        credentialManager = CredentialManager.create(this)

        if (!GoogleAuthConfig.isConfigured()) {
            loginButton.isEnabled = false
            status.text = getString(R.string.google_login_setup_required)
            return
        }

        val auth = GoogleAuthConfig.auth(this)
        if (auth.currentUser != null) {
            openScanner()
            return
        }

        loginButton.setOnClickListener { signInWithGoogle() }
    }

    private fun signInWithGoogle() {
        loginButton.isEnabled = false
        status.text = getString(R.string.google_login_waiting)

        lifecycleScope.launch {
            try {
                val googleOption = GetGoogleIdOption.Builder()
                    .setFilterByAuthorizedAccounts(false)
                    .setServerClientId(BuildConfig.GOOGLE_WEB_CLIENT_ID)
                    .setAutoSelectEnabled(false)
                    .build()
                val request = GetCredentialRequest.Builder()
                    .addCredentialOption(googleOption)
                    .build()
                val result = credentialManager.getCredential(this@GoogleLoginActivity, request)
                val credential = result.credential

                if (credential !is CustomCredential ||
                    credential.type != GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
                    throw IllegalStateException("Google tidak memulangkan ID token yang sah.")
                }

                val googleToken = GoogleIdTokenCredential.createFrom(credential.data).idToken
                val firebaseCredential = GoogleAuthProvider.getCredential(googleToken, null)
                GoogleAuthConfig.auth(this@GoogleLoginActivity)
                    .signInWithCredential(firebaseCredential)
                    .addOnCompleteListener(this@GoogleLoginActivity) { task ->
                        if (task.isSuccessful && task.result?.user != null) {
                            status.text = getString(R.string.google_login_success)
                            openScanner()
                        } else {
                            loginButton.isEnabled = true
                            status.text = task.exception?.localizedMessage
                                ?: getString(R.string.google_login_failed)
                        }
                    }
            } catch (error: GetCredentialException) {
                loginButton.isEnabled = true
                status.text = error.localizedMessage ?: getString(R.string.google_login_failed)
            } catch (error: Exception) {
                loginButton.isEnabled = true
                status.text = error.localizedMessage ?: getString(R.string.google_login_failed)
            }
        }
    }

    private fun openScanner() {
        startActivity(Intent(this, MainActivity::class.java))
        finish()
    }
}
