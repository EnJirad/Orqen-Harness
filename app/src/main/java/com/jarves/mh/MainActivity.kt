package com.jarves.mh

import android.content.Context
import android.os.Bundle
import android.content.ComponentCallbacks2
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.LayoutDirection.Ltr
import androidx.compose.ui.unit.LayoutDirection.Rtl
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.jarves.mh.ui.AppStrings
import com.jarves.mh.ui.LocaleHelper
import com.jarves.mh.ui.MainViewModel
import com.jarves.mh.ui.PocketDevApp
import com.jarves.mh.ui.theme.PocketTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private var appliedLanguageCode: String? = null

    // Apply the in-app language to the Activity itself, not only to the Compose tree:
    // dialogs, dropdown menus and popups get their own window whose context is the Activity.
    override fun attachBaseContext(newBase: Context) {
        appliedLanguageCode = AppStrings.languageCode(newBase)
        super.attachBaseContext(AppStrings.context(newBase))
    }
    private val mainViewModel: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val vm = mainViewModel
            // Observe ONLY languageCode and themeMode at the Activity root so streaming chat text,
            // agent telemetry, and quota ticks never recompose CompositionLocalProvider or PocketTheme.
            val languageCode by remember(vm) {
                vm.state.map { it.languageCode }.distinctUntilChanged()
            }.collectAsStateWithLifecycle(initialValue = vm.state.value.languageCode)
            val themeMode by remember(vm) {
                vm.state.map { it.themeMode }.distinctUntilChanged()
            }.collectAsStateWithLifecycle(initialValue = vm.state.value.themeMode)
            LaunchedEffect(languageCode) {
                if (languageCode != appliedLanguageCode) recreate()
            }
            val context = LocalContext.current
            val localizedContext = remember(languageCode, context) {
                LocaleHelper.applyLanguage(context, languageCode)
            }
            val localizedConfiguration = localizedContext.resources.configuration
            val layoutDirection: LayoutDirection =
                if (localizedConfiguration.layoutDirection == android.view.View.LAYOUT_DIRECTION_RTL) Rtl else Ltr
            CompositionLocalProvider(
                LocalContext provides localizedContext,
                LocalConfiguration provides localizedConfiguration,
                LocalLayoutDirection provides layoutDirection,
                LocalActivityResultRegistryOwner provides this,
            ) {
                PocketTheme(themeMode = themeMode) {
                    PocketDevApp(vm)
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        window?.decorView?.post {
            runCatching {
                com.jarves.mh.runtime.RuntimeExecutionService.ensureKeepAliveIfEnabled(applicationContext)
            }
            // Offload lazy McpConnectionManager (SQLite + Vault init) & reconnect probe to Dispatchers.IO
            // so app launch / resume never stalls the Android Main Thread.
            lifecycleScope.launch(Dispatchers.IO) {
                runCatching { mainViewModel.mcpConnectionManager.pokeAutoReconnectNow() }
            }
        }
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_MODERATE) {
            mainViewModel.onMemoryTrim(level)
        }
    }
}
