// SPDX-License-Identifier: GPL-3.0-or-later
package zone.ave.potg

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val SOURCE = "github.com/s8n/potg"

/** Something in this app that comes with a license. The [files] are in assets/licenses. */
private class Work(val name: String, val license: String, val notice: String, vararg val files: String)

private const val GPL2 = "GPL 2.0 or later"
private const val NO_WARRANTY =
    "It is distributed in the hope that it will be useful, but without any warranty; without even the implied warranty of " +
        "merchantability or fitness for a particular purpose."

/** Add everything here that ends up in the APK. */
private val WORKS = listOf(
    Work(
        "PrintOnTheGo", "GPL 3.0 or later",
        "PrintOnTheGo is free software: you can redistribute it and/or modify it under the terms of the GNU General Public License " +
            "as published by the Free Software Foundation, either version 3 of the License, or (at your option) any later version. $NO_WARRANTY",
        "GPL-3.0.txt",
    ),
    Work(
        "AndroidX, Jetpack Compose, Kotlin and other libraries", "Apache 2.0",
        "AndroidX and Jetpack Compose, copyright The Android Open Source Project. Kotlin, kotlinx.coroutines, kotlinx.serialization and " +
            "JetBrains annotations, copyright JetBrains s.r.o. and contributors. Guava's ListenableFuture, copyright The Guava Authors. " +
            "JSpecify, copyright The JSpecify Authors.",
        "Apache-2.0.txt",
    ),
    Work(
        "brlaser", GPL2,
        "Copyright 2013 Peter De Wachter. The driver for Brother lasers is a port of brlaser to Kotlin. $NO_WARRANTY",
        "GPL-2.0.txt",
    ),
    Work(
        "captdriver", "GPL 3.0 or later",
        "Copyright 2013 Alexey Galakhov and others. The driver for Canon CAPT lasers is a port of captdriver to Kotlin. $NO_WARRANTY",
        "GPL-3.0.txt",
    ),
    Work(
        "CUPS raster header", "LGPL 2.0",
        "Copyright 1997-2006 by Easy Software Products. foo2zjs uses this header, which describes a file format of the Common UNIX Printing System.",
        "LGPL-2.0.txt",
    ),
    Work(
        "Epson Inkjet Printer Driver (ESC/P-R)", GPL2,
        "Copyright Seiko Epson Corporation 2002-2016. The driver for newer Epson inkjets is a port of it to Kotlin, " +
            "and the list of their models comes from it. $NO_WARRANTY",
        "GPL-2.0.txt",
    ),
    Work(
        "foo2zjs", GPL2,
        "By Rick Richardson. It began as Robert Szalai's pbmtozjs. $NO_WARRANTY",
        "GPL-2.0.txt",
    ),
    Work(
        "Gutenprint", GPL2,
        "Version 5.3.5. Copyright Michael Sweet, Robert Krawitz, Roger Leigh, Sascha Sommer, Solomon Peachy and others, who are listed below. $NO_WARRANTY",
        "Gutenprint-AUTHORS.txt", "GPL-2.0.txt",
    ),
    Work(
        "HPLIP", "BSD, GPL 2.0 or later",
        "Copyright 1996-2015 HP Co. The driver for HP printers uses the open source part of hpcups from HPLIP 3.25.8, and the list of " +
            "HP models comes from it. Its file ErnieFilter.cpp is under the GPL 2.0 or later. $NO_WARRANTY",
        "HPLIP-BSD.txt", "GPL-2.0.txt",
    ),
    Work(
        "JBIG-KIT", GPL2,
        "Copyright 1995-2014 Markus Kuhn. Included in foo2zjs. $NO_WARRANTY",
        "GPL-2.0.txt",
    ),
    Work(
        "Mini-XML", "LGPL 2.0 or later",
        "Copyright 2003 by Michael Sweet. Included in Gutenprint. $NO_WARRANTY",
        "LGPL-2.0.txt",
    ),
    Work(
        "Schibsted Grotesk", "SIL Open Font License 1.1",
        "Copyright 2023 The Schibsted-Grotesk Project Authors. The typeface of this app.",
        "OFL-1.1.txt",
    ),
)

@Composable
fun SettingsScreen(state: UiState, model: MainViewModel, onBack: () -> Unit, onLicenses: () -> Unit) = Column(Modifier.fillMaxSize()) {
    ScreenTitle("Settings", onBack)
    Column(
        Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding().padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
        Arrangement.spacedBy(24.dp),
    ) {
        if (WALLPAPER_COLORS) {
            Group("Appearance") {
                Toggle("Colors from your wallpaper", state.wallpaperColors, Modifier.padding(horizontal = 16.dp), model::setWallpaperColors)
            }
        }
        Group("About") {
            Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.app_name), Modifier.weight(1f))
                Muted("Version ${BuildConfig.VERSION_NAME}")
            }
            Line()
            val browser = LocalUriHandler.current
            // Fails if there is no browser, in which case the address is still there to read.
            LinkRow("Source code", SOURCE) { runCatching { browser.openUri("https://$SOURCE") } }
            Line()
            LinkRow("Licenses", "Free software in this app", onLicenses)
        }
    }
}

@Composable
private fun LinkRow(title: String, detail: String, onClick: () -> Unit) = Row(
    Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 10.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    Column(Modifier.weight(1f).padding(end = 12.dp)) {
        Text(title, style = MaterialTheme.typography.labelLarge)
        Muted(detail)
    }
    Icon(Icons.Next, null)
}

@Composable
fun LicensesScreen(onBack: () -> Unit, onOpen: (Int) -> Unit) = Column(Modifier.fillMaxSize()) {
    ScreenTitle("Licenses", onBack)
    Column(Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding().padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp)) {
        Card {
            WORKS.forEachIndexed { i, work ->
                if (i > 0) Line()
                LinkRow(work.name, work.license) { onOpen(i) }
            }
        }
    }
}

@Composable
fun LicenseScreen(index: Int, onBack: () -> Unit) = Column(Modifier.fillMaxSize()) {
    val work = WORKS[index]
    val context = LocalContext.current
    val paragraphs by produceState(emptyList<String>(), work) {
        value = withContext(Dispatchers.IO) {
            work.files.flatMap { file -> paragraphs(context.assets.open("licenses/$file").bufferedReader().use { it.readText() }) }
        }
    }
    ScreenTitle(work.name, onBack)
    SelectionContainer {
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 20.dp, end = 20.dp, top = 8.dp,
                bottom = 24.dp + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding(),
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item { Text(work.license, style = MaterialTheme.typography.titleMedium) }
            item { Text(work.notice) }
            item { Line() }
            items(paragraphs) { Text(it, style = MaterialTheme.typography.bodyMedium) }
        }
    }
}

/** Undoes the line breaks of a text that was wrapped for a terminal, but keeps short lines such as those in lists. */
private fun paragraphs(text: String) = text.replace("\u000c", "").split(Regex("\\r?\\n[ \\t]*\\r?\\n")).map { block ->
    val lines = block.lines().map { it.trim().replace(Regex("\\s+"), " ") }.filter { it.isNotEmpty() }
    buildString {
        lines.forEachIndexed { i, line ->
            if (i > 0) append(if (lines[i - 1].length < 50) '\n' else ' ')
            append(line)
        }
    }
}.filter { it.isNotEmpty() }
