package com.aifusion.scanner

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import java.util.Locale

/** Foreground-only OpenStreetMap view. GPS starts only after the user grants permission. */
class LiveMapActivity : ComponentActivity(), LocationListener {
    private lateinit var locationManager: LocationManager
    private lateinit var mapView: WebView
    private lateinit var statusView: TextView
    private var mapReady = false
    private var latestLocation: Location? = null
    private var locationEnabled = false

    private val permissionRequest = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        val granted = grants[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            grants[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        if (granted) startLiveLocation()
        else statusView.text = "Location permission not granted"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        locationManager = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(245, 248, 250))
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(10))
            setBackgroundColor(Color.WHITE)
        }
        val title = TextView(this).apply {
            text = "Live Map"
            textSize = 20f
            setTextColor(Color.rgb(20, 38, 48))
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        }
        statusView = TextView(this).apply {
            text = "Location is off • enable to show your position"
            textSize = 12f
            setTextColor(Color.rgb(80, 100, 110))
            setPadding(0, dp(4), 0, dp(8))
        }
        val allowButton = Button(this).apply {
            text = "Allow live location"
            isAllCaps = false
            setOnClickListener { requestLocationPermission() }
        }
        header.addView(title)
        header.addView(statusView)
        header.addView(allowButton)
        root.addView(header, LinearLayout.LayoutParams(-1, -2))

        mapView = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    mapReady = true
                    latestLocation?.let { showLocationOnMap(it) }
                }
            }
        }
        root.addView(mapView, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        mapView.loadDataWithBaseURL("https://openstreetmap.org/", MAP_HTML, "text/html", "UTF-8", null)
    }

    private fun requestLocationPermission() {
        val fine = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (fine || coarse) startLiveLocation()
        else permissionRequest.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
    }

    @Suppress("MissingPermission")
    private fun startLiveLocation() {
        val fine = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (!fine && !coarse) return
        locationEnabled = true
        statusView.text = "Finding GPS position…"
        try {
            val providers = locationManager.getProviders(true).filter { provider ->
                provider == LocationManager.NETWORK_PROVIDER ||
                    (fine && provider == LocationManager.GPS_PROVIDER)
            }
            providers.forEach { provider ->
                locationManager.requestLocationUpdates(provider, 1000L, 1f, this)
                locationManager.getLastKnownLocation(provider)?.let { onLocationChanged(it) }
            }
            if (providers.isEmpty()) statusView.text = "No location provider is available"
        } catch (error: SecurityException) {
            locationEnabled = false
            statusView.text = "Location permission is required"
        } catch (error: Exception) {
            statusView.text = "Location unavailable • " + (error.message ?: "provider error")
        }
    }

    override fun onLocationChanged(location: Location) {
        latestLocation = location
        val accuracy = if (location.hasAccuracy()) " ±${location.accuracy.toInt()}m" else ""
        statusView.text = String.format(Locale.US, "LIVE • %.6f, %.6f%s", location.latitude, location.longitude, accuracy)
        if (mapReady) showLocationOnMap(location)
    }

    private fun showLocationOnMap(location: Location) {
        val script = String.format(
            Locale.US,
            "window.setDeviceLocation(%.7f, %.7f, %.1f);",
            location.latitude,
            location.longitude,
            if (location.hasAccuracy()) location.accuracy else 0f
        )
        mapView.evaluateJavascript(script, null)
    }

    override fun onPause() {
        if (::locationManager.isInitialized && locationEnabled) runCatching { locationManager.removeUpdates(this) }
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        if (locationEnabled) startLiveLocation()
    }

    override fun onDestroy() {
        if (::locationManager.isInitialized) runCatching { locationManager.removeUpdates(this) }
        if (::mapView.isInitialized) mapView.destroy()
        super.onDestroy()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        private val MAP_HTML = """
            <!doctype html><html><head>
            <meta name="viewport" content="width=device-width, initial-scale=1, maximum-scale=1">
            <link rel="stylesheet" href="https://unpkg.com/leaflet@1.9.4/dist/leaflet.css">
            <script src="https://unpkg.com/leaflet@1.9.4/dist/leaflet.js"></script>
            <style>html,body,#map{height:100%;width:100%;margin:0;background:#edf2f4}.leaflet-control-attribution{font-size:10px}</style>
            </head><body><div id="map"></div><script>
              const map=L.map('map',{zoomControl:true}).setView([3.139,101.6869],12);
              L.tileLayer('https://{s}.tile.openstreetmap.org/{z}/{x}/{y}.png',{maxZoom:19,attribution:'© OpenStreetMap contributors'}).addTo(map);
              let marker=null,accuracyCircle=null;
              window.setDeviceLocation=function(lat,lon,accuracy){
                const point=[lat,lon];
                if(!marker) marker=L.marker(point).addTo(map).bindPopup('Your live location');
                else marker.setLatLng(point);
                if(!accuracyCircle) accuracyCircle=L.circle(point,{radius:Math.max(accuracy,8),color:'#168b83',fillOpacity:.12}).addTo(map);
                else accuracyCircle.setLatLng(point).setRadius(Math.max(accuracy,8));
                map.setView(point,Math.max(map.getZoom(),16),{animate:true});
              };
            </script></body></html>
        """.trimIndent()
    }
}
