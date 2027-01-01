package com.meernasir.githubmanager

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.core.content.ContextCompat
import com.meernasir.githubmanager.data.Screen
import com.meernasir.githubmanager.ui.AboutScreen
import com.meernasir.githubmanager.ui.ActionsScreen
import com.meernasir.githubmanager.ui.ApksScreen
import com.meernasir.githubmanager.ui.AppTheme
import com.meernasir.githubmanager.ui.BranchesScreen
import com.meernasir.githubmanager.ui.CollabsScreen
import com.meernasir.githubmanager.ui.CommitsScreen
import com.meernasir.githubmanager.ui.EditFileScreen
import com.meernasir.githubmanager.ui.ErrorLogScreen
import com.meernasir.githubmanager.ui.EditRepoScreen
import com.meernasir.githubmanager.ui.FilesScreen
import com.meernasir.githubmanager.ui.GlobalDialogs
import com.meernasir.githubmanager.ui.HomeScreen
import com.meernasir.githubmanager.ui.KeyProfileScreen
import com.meernasir.githubmanager.ui.LoginScreen
import com.meernasir.githubmanager.ui.NewFileScreen
import com.meernasir.githubmanager.ui.NewReleaseScreen
import com.meernasir.githubmanager.ui.NewRepoScreen
import com.meernasir.githubmanager.ui.PickerScreen
import com.meernasir.githubmanager.ui.ReleasesScreen
import com.meernasir.githubmanager.ui.SettingsScreen
import com.meernasir.githubmanager.ui.SigningScreen
import com.meernasir.githubmanager.ui.TextScreen
import com.meernasir.githubmanager.ui.TokenInfoScreen
import com.meernasir.githubmanager.ui.ViewFileScreen
import com.meernasir.githubmanager.ui.WebLoginScreen

class MainActivity : ComponentActivity() {
    private val vm: AppVM by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        A11y.view = window.decorView
        setContent {
            val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
            val multiLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris -> vm.onSystemMulti(uris) }
            val singleLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> vm.onSystemSingle(uri) }

            LaunchedEffect(Unit) {
                if (Build.VERSION.SDK_INT >= 33 &&
                    ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                ) notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
            LaunchedEffect(vm.pickMultiTick) { if (vm.pickMultiTick > 0) multiLauncher.launch(arrayOf("*/*")) }
            LaunchedEffect(vm.pickSingleTick) { if (vm.pickSingleTick > 0) singleLauncher.launch(arrayOf("*/*")) }

            BackHandler { if (!vm.onBack()) finish() }

            AppTheme(vm.dark) {
                val entry = vm.stack.lastOrNull()
                if (entry != null) {
                    key(entry.id) { ScreenHost(vm, entry.screen) }
                }
                GlobalDialogs(vm)
            }
        }
        if (savedInstanceState == null) handleIncomingIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    /** "Open with" and the Share menu: files or folders sent to this app are offered for a repository. */
    @Suppress("DEPRECATION")
    private fun handleIncomingIntent(i: Intent?) {
        if (i == null) return
        val uris = ArrayList<Uri>()
        when (i.action) {
            Intent.ACTION_VIEW -> i.data?.let { uris.add(it) }
            Intent.ACTION_SEND -> (i.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))?.let { uris.add(it) }
            Intent.ACTION_SEND_MULTIPLE -> i.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)?.let { uris.addAll(it) }
            else -> return
        }
        val clip = i.clipData
        if (uris.isEmpty() && clip != null) {
            for (k in 0 until clip.itemCount) clip.getItemAt(k).uri?.let { uris.add(it) }
        }
        val action = i.action
        i.action = null // handled once
        if (uris.isEmpty()) {
            if (action == Intent.ACTION_SEND || action == Intent.ACTION_SEND_MULTIPLE) {
                vm.say("GitHub Manager receives files and folders. Plain text cannot be sent here.")
            }
            return
        }
        vm.handleIncoming(uris)
    }
}

@Composable
private fun ScreenHost(vm: AppVM, s: Screen) {
    when (s) {
        is Screen.Login -> LoginScreen(vm)
        is Screen.Home -> HomeScreen(vm)
        is Screen.NewRepo -> NewRepoScreen(vm)
        is Screen.EditRepo -> EditRepoScreen(vm, s)
        is Screen.Files -> FilesScreen(vm, s)
        is Screen.ViewFile -> ViewFileScreen(vm, s)
        is Screen.EditFile -> EditFileScreen(vm, s)
        is Screen.NewFile -> NewFileScreen(vm, s)
        is Screen.Commits -> CommitsScreen(vm, s)
        is Screen.Releases -> ReleasesScreen(vm, s)
        is Screen.NewRelease -> NewReleaseScreen(vm, s)
        is Screen.Branches -> BranchesScreen(vm, s)
        is Screen.Collabs -> CollabsScreen(vm, s)
        is Screen.Actions -> ActionsScreen(vm, s)
        is Screen.Apks -> ApksScreen(vm)
        is Screen.Signing -> SigningScreen(vm, s)
        is Screen.KeyProfile -> KeyProfileScreen(vm)
        is Screen.Settings -> SettingsScreen(vm)
        is Screen.ErrorLog -> ErrorLogScreen(vm)
        is Screen.About -> AboutScreen(vm)
        is Screen.TokenInfo -> TokenInfoScreen(vm)
        is Screen.WebLogin -> WebLoginScreen(vm)
        is Screen.Text -> TextScreen(vm, s)
        is Screen.Picker -> PickerScreen(vm, s)
    }
}
