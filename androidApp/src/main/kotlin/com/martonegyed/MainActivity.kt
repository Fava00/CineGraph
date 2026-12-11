package com.martonegyed

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.tooling.preview.Preview
import com.martonegyed.data.local.account.SecureStoreFactory
import com.martonegyed.data.local.database.DatabaseDriverFactory

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        com.martonegyed.core.util.appContext = applicationContext
        setContent {
            App(driverFactory = DatabaseDriverFactory(applicationContext), secureStoreFactory = SecureStoreFactory(applicationContext))
        }
    }
}

@Preview
@Composable
fun AppAndroidPreview() {
    val context = LocalContext.current
    App(driverFactory = DatabaseDriverFactory(context), secureStoreFactory = SecureStoreFactory(context))
}
