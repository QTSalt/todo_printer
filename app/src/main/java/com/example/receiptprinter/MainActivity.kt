package com.example.receiptprinter

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteScaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewScreenSizes
import androidx.compose.ui.unit.dp
import com.example.receiptprinter.network.PrinterClient
import com.example.receiptprinter.network.buildTodoPrintRequest
import com.example.receiptprinter.ui.theme.ReceiptPrinterTheme
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            ReceiptPrinterTheme {
                ReceiptPrinterApp()
            }
        }
    }
}

@PreviewScreenSizes
@Composable
fun ReceiptPrinterApp() {
    var currentDestination by rememberSaveable { mutableStateOf(AppDestinations.HOME) }

    NavigationSuiteScaffold(
        navigationSuiteItems = {
            AppDestinations.entries.forEach {
                item(
                    icon = {
                        Icon(
                            painterResource(it.icon),
                            contentDescription = it.label
                        )
                    },
                    label = { Text(it.label) },
                    selected = it == currentDestination,
                    onClick = { currentDestination = it }
                )
            }
        }
    ) {
        Scaffold(modifier = Modifier.fillMaxSize()) { innerPadding ->
            PrintRequestScreen(modifier = Modifier.padding(innerPadding))
        }
    }
}

enum class AppDestinations(
    val label: String,
    val icon: Int,
) {
    HOME("Home", R.drawable.ic_home),
    FAVORITES("Favorites", R.drawable.ic_favorite),
    PROFILE("Profile", R.drawable.ic_account_box),
}

/**
 * Minimal test screen: builds a TODO-ticket UserPrintRequest from the
 * entered fields and sends it through PrinterClient -> printer-relay
 * Cloud Function -> Pub/Sub -> (eventually) the Raspberry Pi printer.
 */
@Composable
fun PrintRequestScreen(modifier: Modifier = Modifier) {
    var userName by rememberSaveable { mutableStateOf("Quinn") }
    var header by rememberSaveable { mutableStateOf("Today's TODOs") }
    var itemsText by rememberSaveable { mutableStateOf("Buy milk\nWalk the dog\nShip the app") }
    var status by rememberSaveable { mutableStateOf<String?>(null) }
    var isSending by rememberSaveable { mutableStateOf(false) }

    val printerClient = remember { PrinterClient() }
    val scope = rememberCoroutineScope()

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        OutlinedTextField(
            value = userName,
            onValueChange = { userName = it },
            label = { Text("User name") },
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = header,
            onValueChange = { header = it },
            label = { Text("Ticket header") },
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = itemsText,
            onValueChange = { itemsText = it },
            label = { Text("Items (one per line)") },
            modifier = Modifier.fillMaxWidth()
        )
        Button(
            onClick = {
                val items = itemsText.lines().map { it.trim() }.filter { it.isNotEmpty() }
                val request = buildTodoPrintRequest(userName, header, items)
                isSending = true
                status = null
                scope.launch {
                    when (val result = printerClient.send(request)) {
                        is PrinterClient.SendResult.Success ->
                            status = "Sent! ${result.messageId.orEmpty()}"
                        is PrinterClient.SendResult.Failure ->
                            status = "Failed: ${result.message}"
                    }
                    isSending = false
                }
            },
            enabled = !isSending,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(if (isSending) "Sending..." else "Send to printer")
        }
        if (isSending) {
            CircularProgressIndicator()
        }
        status?.let { Text(it) }
    }
}

@Composable
fun Greeting(name: String, modifier: Modifier = Modifier) {
    Text(
        text = "Hello $name!",
        modifier = modifier
    )
}

@Preview(showBackground = true)
@Composable
fun GreetingPreview() {
    ReceiptPrinterTheme {
        Greeting("Android")
    }
}