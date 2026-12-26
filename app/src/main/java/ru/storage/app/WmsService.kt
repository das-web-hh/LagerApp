package ru.storage.app

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** Окно «WMS Service»: «Партия» и «Отчёт инвентаризации» (только администратору). */
@Composable
fun WmsServiceScreen(prefs: Prefs, onBack: () -> Unit) {
    var batches by rememberSaveable { mutableStateOf(false) }
    var report by rememberSaveable { mutableStateOf(false) }
    if (batches) {
        BatchesScreen(prefs) { batches = false }
        return
    }
    if (report && Session.isAdmin) {
        InvReportScreen { report = false }
        return
    }
    BackHandler(onBack = onBack)
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Row(Modifier.height(48.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack, contentPadding = PaddingValues(horizontal = 8.dp)) { Text("← Назад") }
            Text("WMS Service", style = MaterialTheme.typography.titleLarge)
        }
        Spacer(Modifier.height(12.dp))
        Button(onClick = { batches = true }, modifier = Modifier.fillMaxWidth().height(56.dp)) { Text("Партия") }
        if (Session.isAdmin) {
            Spacer(Modifier.height(10.dp))
            Button(onClick = { report = true }, modifier = Modifier.fillMaxWidth().height(56.dp)) { Text("Отчёт инвентаризации") }
        }
    }
}
