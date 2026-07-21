package com.example.receiptprinter

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewScreenSizes
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.receiptprinter.network.PrinterClient
import com.example.receiptprinter.network.buildPrintRequest
import com.example.receiptprinter.network.buildTodoTicketRequest
import com.example.receiptprinter.proto.UserPrintRequest
import com.example.receiptprinter.tickets.asciiArtPieces
import com.example.receiptprinter.tickets.motivationalQuotes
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
            TicketFlowScreen(modifier = Modifier.padding(innerPadding))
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

private val ticketTypes = listOf(
    UserPrintRequest.TicketType.TODO,
    UserPrintRequest.TicketType.MENU,
    UserPrintRequest.TicketType.GROCERY_LIST,
    UserPrintRequest.TicketType.ASCII,
)

private fun UserPrintRequest.TicketType.label(): String = when (this) {
    UserPrintRequest.TicketType.TODO -> "To-Do List"
    UserPrintRequest.TicketType.MENU -> "Menu"
    UserPrintRequest.TicketType.GROCERY_LIST -> "Grocery List"
    UserPrintRequest.TicketType.ASCII -> "ASCII Art"
    else -> this.name
}

/**
 * Page 1: pick a ticket type. Page 2: a type-specific form. Just local
 * Compose state instead of a navigation library, to match this app's
 * existing minimal setup.
 */
@Composable
fun TicketFlowScreen(modifier: Modifier = Modifier) {
    var selectedType by rememberSaveable { mutableStateOf<String?>(null) }

    if (selectedType == null) {
        TicketTypeSelector(
            modifier = modifier,
            onNext = { selectedType = it.name }
        )
    } else {
        TicketFormScreen(
            modifier = modifier,
            ticketType = UserPrintRequest.TicketType.valueOf(selectedType!!),
            onBack = { selectedType = null }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TicketTypeSelector(modifier: Modifier = Modifier, onNext: (UserPrintRequest.TicketType) -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    var selected by rememberSaveable { mutableStateOf(ticketTypes.first().name) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text("What do you want to print?", style = MaterialTheme.typography.titleLarge)

        ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { expanded = it }) {
            OutlinedTextField(
                value = UserPrintRequest.TicketType.valueOf(selected).label(),
                onValueChange = {},
                readOnly = true,
                label = { Text("Ticket type") },
                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
                modifier = Modifier.menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable).fillMaxWidth()
            )
            ExposedDropdownMenu(
                expanded = expanded,
                onDismissRequest = { expanded = false }
            ) {
                ticketTypes.forEach { type ->
                    DropdownMenuItem(
                        text = { Text(type.label()) },
                        onClick = {
                            selected = type.name
                            expanded = false
                        }
                    )
                }
            }
        }

        Button(
            onClick = { onNext(UserPrintRequest.TicketType.valueOf(selected)) },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Next")
        }
    }
}

@Composable
fun TicketFormScreen(
    ticketType: UserPrintRequest.TicketType,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        TextButton(onClick = onBack) { Text("< Back") }
        Text(ticketType.label(), style = MaterialTheme.typography.titleLarge)

        when (ticketType) {
            UserPrintRequest.TicketType.TODO -> TodoTicketForm()
            UserPrintRequest.TicketType.ASCII -> AsciiTicketForm()
            else -> GenericTicketForm(ticketType)
        }
    }
}

/**
 * TODO prints one physical ticket per item -- each line in "Items" becomes
 * its own separate print job, with a random quote and random ASCII art on
 * every ticket.
 */
@Composable
fun TodoTicketForm() {
    var userName by rememberSaveable { mutableStateOf("Quinn") }
    var header by rememberSaveable { mutableStateOf("Today's TODOs") }
    var itemsText by rememberSaveable { mutableStateOf("Buy milk\nWalk the dog\nShip the app") }
    var status by rememberSaveable { mutableStateOf<String?>(null) }
    var isSending by rememberSaveable { mutableStateOf(false) }

    val printerClient = remember { PrinterClient() }
    val scope = rememberCoroutineScope()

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
        label = { Text("Items (one per line -- each prints its own ticket)") },
        modifier = Modifier.fillMaxWidth()
    )

    Button(
        onClick = {
            val items = itemsText.lines().map { it.trim() }.filter { it.isNotEmpty() }
            isSending = true
            status = null
            scope.launch {
                var successCount = 0
                for ((index, item) in items.withIndex()) {
                    status = "Printing ${index + 1} of ${items.size}..."
                    val request = buildTodoTicketRequest(
                        userName = userName,
                        header = header,
                        item = item,
                        quote = motivationalQuotes.random(),
                        asciiArt = asciiArtPieces.random(),
                    )
                    when (val result = printerClient.send(request)) {
                        is PrinterClient.SendResult.Success -> successCount++
                        is PrinterClient.SendResult.Failure -> {
                            status = "Failed on \"$item\" (${index + 1} of ${items.size}): ${result.message}"
                            isSending = false
                            return@launch
                        }
                    }
                }
                status = "Printed $successCount ticket(s)."
                isSending = false
            }
        },
        enabled = !isSending && itemsText.isNotBlank(),
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(if (isSending) "Printing..." else "Print tickets")
    }
    if (isSending) {
        CircularProgressIndicator()
    }
    status?.let { Text(it) }
}

/**
 * ASCII: a horizontally scrolling gallery of the built-in artworks (tap a
 * thumbnail to select it, with a larger readable preview below), then one
 * ticket sent with just that single artwork as the ticket body.
 */
@Composable
fun AsciiTicketForm() {
    var userName by rememberSaveable { mutableStateOf("Quinn") }
    var header by rememberSaveable { mutableStateOf("") }
    var selectedIndex by rememberSaveable { mutableStateOf(0) }
    var status by rememberSaveable { mutableStateOf<String?>(null) }
    var isSending by rememberSaveable { mutableStateOf(false) }

    val printerClient = remember { PrinterClient() }
    val scope = rememberCoroutineScope()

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

    Text("Pick an artwork", style = MaterialTheme.typography.titleMedium)

    LazyRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        itemsIndexed(asciiArtPieces) { index, art ->
            val selected = index == selectedIndex
            Card(
                onClick = { selectedIndex = index },
                colors = CardDefaults.cardColors(
                    containerColor = if (selected) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceVariant
                    }
                ),
                border = if (selected) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null,
                modifier = Modifier
                    .width(140.dp)
                    .height(170.dp)
            ) {
                Column(modifier = Modifier.padding(6.dp)) {
                    Text("#${index + 1}", style = MaterialTheme.typography.labelSmall)
                    Text(
                        text = art,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 3.sp,
                        lineHeight = 3.sp,
                        maxLines = 28,
                        overflow = TextOverflow.Clip
                    )
                }
            }
        }
    }

    Text("Preview", style = MaterialTheme.typography.titleMedium)
    Card(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = asciiArtPieces[selectedIndex],
            fontFamily = FontFamily.Monospace,
            fontSize = 7.sp,
            lineHeight = 7.sp,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 220.dp)
                .verticalScroll(rememberScrollState())
                .padding(8.dp)
        )
    }

    Button(
        onClick = {
            val request = buildPrintRequest(
                userName = userName,
                ticketType = UserPrintRequest.TicketType.ASCII,
                header = header,
                items = listOf(asciiArtPieces[selectedIndex]),
            )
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

/** MENU / GROCERY_LIST: one combined ticket, items sent as-is. */
@Composable
fun GenericTicketForm(ticketType: UserPrintRequest.TicketType) {
    var userName by rememberSaveable { mutableStateOf("Quinn") }
    var header by rememberSaveable { mutableStateOf("") }
    var itemsText by rememberSaveable { mutableStateOf("") }
    var status by rememberSaveable { mutableStateOf<String?>(null) }
    var isSending by rememberSaveable { mutableStateOf(false) }

    val printerClient = remember { PrinterClient() }
    val scope = rememberCoroutineScope()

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
            val request = buildPrintRequest(userName, ticketType, header, items)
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
