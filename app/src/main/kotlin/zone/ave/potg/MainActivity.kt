// SPDX-License-Identifier: GPL-3.0-or-later
package zone.ave.potg

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels

class MainActivity : ComponentActivity() {
    private val model: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) handle(intent)
        setContent { App(model) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    override fun onStart() {
        super.onStart()
        model.refreshPrinters()
        model.startDiscovery()
    }

    override fun onStop() {
        super.onStop()
        // Turning the phone should not start the search again.
        if (!isChangingConfigurations) model.stopDiscovery()
    }

    private fun handle(intent: Intent) {
        // Going back to the app from the list of recent apps repeats the intent that once started it.
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        val uris = when (intent.action) {
            Intent.ACTION_VIEW -> listOfNotNull(intent.data)
            // The shared files are in the clip data for both kinds of SEND.
            Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE ->
                intent.clipData?.let { clip -> (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).uri } }.orEmpty()
            else -> emptyList()
        }
        // Only content from other apps; a file: URI could point at our own private files.
        model.open(uris.filter { it.scheme == "content" })
    }
}
