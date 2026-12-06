package com.inexunx.otgflasher.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.InsertDriveFile
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.inexunx.otgflasher.model.formatBytes
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private data class BrowserEntry(
    val file: File,
    val isDirectory: Boolean,
    val size: Long
)

private data class DirectoryData(
    val entries: List<BrowserEntry>,
    val error: String?
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FileBrowserSheet(
    allFilesAccess: Boolean,
    onRequestAccess: () -> Unit,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
    initialDirectory: String = "/storage/emulated/0"
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var currentDirectory by remember {
        mutableStateOf(
            File(initialDirectory)
                .takeIf { it.isDirectory }
                ?.absolutePath
                ?: "/storage/emulated/0"
        )
    }
    var entries by remember { mutableStateOf<List<BrowserEntry>>(emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }
    var reloadTick by remember { mutableStateOf(0) }

    LaunchedEffect(currentDirectory, reloadTick) {
        loading = true
        error = null
        val result = withContext(Dispatchers.IO) {
            loadDirectory(currentDirectory)
        }
        entries = result.entries
        error = result.error
        loading = false
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.86f)
                .navigationBarsPadding()
                .padding(bottom = 8.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 20.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Outlined.FolderOpen,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = "Seleccionar imagen",
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = 10.dp),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                IconButton(
                    onClick = {
                        val parent = File(currentDirectory).parentFile
                        if (parent != null) {
                            currentDirectory = parent.absolutePath
                        }
                    },
                    enabled = File(currentDirectory).parentFile != null
                ) {
                    Icon(
                        imageVector = Icons.Outlined.ArrowUpward,
                        contentDescription = "Subir carpeta"
                    )
                }
                IconButton(onClick = { reloadTick++ }) {
                    Icon(
                        imageVector = Icons.Outlined.Refresh,
                        contentDescription = "Actualizar carpeta"
                    )
                }
            }

            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 8.dp)
            ) {
                Text(
                    text = currentDirectory,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (!allFilesAccess) {
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 4.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Se necesita acceso total para explorar todo el almacenamiento.",
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                        Button(
                            onClick = onRequestAccess,
                            shape = RoundedCornerShape(50)
                        ) {
                            Text("Conceder")
                        }
                    }
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
            ) {
                when {
                    loading -> {
                        CircularProgressIndicator(
                            modifier = Modifier.align(Alignment.Center)
                        )
                    }

                    error != null -> {
                        Column(
                            modifier = Modifier
                                .align(Alignment.Center)
                                .padding(24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(
                                text = error ?: "",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.error
                            )
                            Button(
                                onClick = { reloadTick++ },
                                modifier = Modifier.padding(top = 12.dp),
                                shape = RoundedCornerShape(50)
                            ) {
                                Text("Reintentar")
                            }
                        }
                    }

                    entries.isEmpty() -> {
                        Text(
                            text = "No hay imágenes compatibles en esta carpeta",
                            modifier = Modifier.align(Alignment.Center),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    else -> {
                        LazyColumn(modifier = Modifier.fillMaxSize()) {
                            items(entries, key = { it.file.absolutePath }) { entry ->
                                BrowserRow(
                                    entry = entry,
                                    onClick = {
                                        if (entry.isDirectory) {
                                            currentDirectory = entry.file.absolutePath
                                        } else {
                                            onSelect(entry.file.absolutePath)
                                            onDismiss()
                                        }
                                    }
                                )
                                HorizontalDivider(
                                    modifier = Modifier.padding(horizontal = 20.dp),
                                    color = MaterialTheme.colorScheme.outlineVariant
                                        .copy(alpha = 0.5f)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BrowserRow(entry: BrowserEntry, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = if (entry.isDirectory) {
                Icons.Outlined.Folder
            } else {
                Icons.Outlined.InsertDriveFile
            },
            contentDescription = null,
            modifier = Modifier.size(24.dp),
            tint = if (entry.isDirectory) {
                MaterialTheme.colorScheme.tertiary
            } else {
                MaterialTheme.colorScheme.primary
            }
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(start = 14.dp)
        ) {
            Text(
                text = entry.file.name,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (!entry.isDirectory) {
                Text(
                    text = formatBytes(entry.size),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

private fun loadDirectory(path: String): DirectoryData {
    val directory = File(path)
    if (!directory.isDirectory) {
        return DirectoryData(emptyList(), "La carpeta ya no existe")
    }

    val files = try {
        directory.listFiles()
    } catch (t: Throwable) {
        return DirectoryData(
            emptyList(),
            "No se pudo leer la carpeta: ${t.message ?: t.javaClass.simpleName}"
        )
    } ?: return DirectoryData(
        emptyList(),
        "Sin acceso a esta carpeta. Concede el acceso total."
    )

    val directories = files
        .filter { it.isDirectory }
        .sortedBy { it.name.lowercase() }
        .map { BrowserEntry(it, true, 0L) }

    val images = files
        .filter { it.isFile && isImageName(it.name) }
        .sortedBy { it.name.lowercase() }
        .map { BrowserEntry(it, false, it.length()) }

    return DirectoryData(directories + images, null)
}

private fun isImageName(name: String): Boolean {
    val lower = name.lowercase()
    return lower.endsWith(".img") ||
        lower.endsWith(".bin") ||
        lower.endsWith(".raw") ||
        lower.endsWith(".img.sparse")
}
