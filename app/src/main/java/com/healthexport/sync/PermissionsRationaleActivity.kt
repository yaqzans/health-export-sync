package com.healthexport.sync

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

class PermissionsRationaleActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            com.healthexport.sync.ui.AppTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(24.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        Text(
                            text = "Health Export Sync Privacy Policy",
                            style = MaterialTheme.typography.headlineSmall
                        )
                        Text(
                            text = "Health Export Sync reads your selected Health Connect data solely to export it directly to the Google Sheet Web App URL that you configure.",
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Text(
                            text = "No third-party servers, analytics, or ads are used. Your data goes straight from your phone to your own Google Sheet.",
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Button(onClick = { finish() }) {
                            Text("Close")
                        }
                    }
                }
            }
        }
    }
}
