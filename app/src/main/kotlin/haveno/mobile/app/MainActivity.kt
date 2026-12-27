package haveno.mobile.app

import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.runtime.mutableStateOf
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import haveno.mobile.app.ui.App
import haveno.mobile.app.ui.HavenoTheme

class MainActivity : FragmentActivity() {
    /** Where a tapped notification leads. Consumed by the UI. */
    private val route = mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) route.value = intent.getStringExtra(ROUTE)
        val graph = (application as HavenoApplication).graph
        setContent { HavenoTheme { App(graph, route) } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra(ROUTE)?.let { route.value = it }
    }

    /** Fingerprint, face, or the phone's own PIN. Calls [onSuccess] only if the user proved it is them. */
    fun authenticate(reason: String, onFailure: (String) -> Unit = {}, onSuccess: () -> Unit) {
        val prompt = BiometricPrompt(this, ContextCompat.getMainExecutor(this), object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = onSuccess()
            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) = onFailure(errString.toString())
        })
        prompt.authenticate(BiometricPrompt.PromptInfo.Builder().setTitle(getString(R.string.app_name)).setSubtitle(reason).setAllowedAuthenticators(LOCK).build())
    }

    val canLock: Boolean get() = BiometricManager.from(this).canAuthenticate(LOCK) == BiometricManager.BIOMETRIC_SUCCESS

    companion object {
        const val ROUTE = "route"
        private const val LOCK = BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL
    }
}
