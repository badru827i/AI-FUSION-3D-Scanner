# Google Login setup — Vision Core

Google Login is implemented with Android Credential Manager, Google ID token
credentials and Firebase Authentication. Scanning remains on-device and can
continue offline after a successful sign-in.

## 1. Firebase project

1. Open https://console.firebase.google.com/ and create/select a Firebase project.
2. Add an Android app with package name `com.aifusion.scanner`.
3. Add your development and release SHA-1 and SHA-256 signing certificate fingerprints.
4. In Authentication → Sign-in method, enable Google.
5. Copy the Firebase Android app values: API key, App ID, Project ID and Project number.
6. In Google Cloud/Firebase OAuth settings, create or obtain the **Web application** OAuth client ID. Use the Web client ID, not the Android client ID.

## 2. Configure local build

Create or edit the root `local.properties` file (do not commit it):

```properties
FIREBASE_API_KEY=your_firebase_api_key
FIREBASE_APP_ID=your_firebase_android_app_id
FIREBASE_PROJECT_ID=your_firebase_project_id
FIREBASE_SENDER_ID=your_firebase_project_number
GOOGLE_WEB_CLIENT_ID=your_web_oauth_client_id
```

The Gradle build reads these values locally. For CI, define environment variables
with the same names as GitHub Actions secrets and expose them to the Gradle job.

## 3. GitHub Actions

Add repository Actions secrets named:
- `FIREBASE_API_KEY`
- `FIREBASE_APP_ID`
- `FIREBASE_PROJECT_ID`
- `FIREBASE_SENDER_ID`
- `GOOGLE_WEB_CLIENT_ID`

Pass them to the Gradle build environment. Never commit `local.properties`,
OAuth client secrets, service-account keys, or Firebase Admin credentials.

## 4. Important

- Google sign-in requires an internet connection.
- After Firebase confirms the account, scanner inference and scan storage remain local.
- The repository intentionally contains no real Firebase/OAuth credentials.
- Until the project values are supplied, the login screen shows a setup message and
  disables the Google button rather than pretending authentication is working.
