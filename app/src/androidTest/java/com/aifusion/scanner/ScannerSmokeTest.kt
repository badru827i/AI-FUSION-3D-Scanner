package com.aifusion.scanner

import android.Manifest
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.rule.GrantPermissionRule
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.espresso.matcher.ViewMatchers.withEffectiveVisibility
import androidx.test.espresso.matcher.ViewMatchers.Visibility

@RunWith(AndroidJUnit4::class)
class ScannerSmokeTest {
    @get:Rule
    val cameraPermission: GrantPermissionRule =
        GrantPermissionRule.grant(Manifest.permission.CAMERA)

    @Test
    fun scannerHomeShowsAutomaticScanControlsAndHidesExportsBeforeScan() {
        ActivityScenario.launch(MainActivity::class.java).use {
            onView(withId(R.id.startScan)).check(matches(withText("Start 3D Scan")))
            onView(withId(R.id.deviceStatus)).check(matches(withText(org.hamcrest.Matchers.containsString("AI-FUSION"))))
            onView(withId(R.id.exportActions))
                .check(matches(withEffectiveVisibility(Visibility.GONE)))
        }
    }
}
