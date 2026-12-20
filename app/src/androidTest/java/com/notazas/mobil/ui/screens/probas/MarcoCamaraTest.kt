package com.notazas.mobil.ui.screens.probas

import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class MarcoCamaraTest {
    @get:Rule val compose = createComposeRule()

    @Test fun oVisorUsaTodaAAlturaSoEnHorizontal() {
        val horizontal = mutableStateOf(false)
        compose.setContent {
            val apaisado = horizontal.value
            MarcoCamara(
                horizontal = apaisado,
                modifier = if (apaisado) Modifier.size(300.dp, 160.dp) else Modifier.size(160.dp, 300.dp),
                cabeceira = { Box(Modifier.height(48.dp)) },
                visor = { Box(Modifier.fillMaxSize().testTag("visor")) },
                controis = { Box(Modifier.height(72.dp)) }
            )
        }
        val visor = compose.onNodeWithTag("visor")
        visor.assertHeightIsEqualTo(180.dp)
        compose.runOnIdle { horizontal.value = true }
        visor.assertWidthIsEqualTo(300.dp).assertHeightIsEqualTo(160.dp)
        compose.runOnIdle { horizontal.value = false }
        visor.assertWidthIsEqualTo(160.dp).assertHeightIsEqualTo(180.dp)
    }

    @Test fun enchePorDefectoEPermiteVerTodaAFolla() {
        assertEquals(PreviewView.ScaleType.FILL_CENTER, escalaCamara(horizontal = true, verTodo = false))
        assertEquals(PreviewView.ScaleType.FIT_CENTER, escalaCamara(horizontal = true, verTodo = true))
        assertEquals(PreviewView.ScaleType.FIT_CENTER, escalaCamara(horizontal = false, verTodo = false))
    }
}
