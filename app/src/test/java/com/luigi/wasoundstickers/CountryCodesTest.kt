package com.luigi.wasoundstickers

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class CountryCodesTest {

    @Test
    fun `prefijos de paises conocidos`() {
        assertEquals(55, CountryCodes.dialCode("BR"))
        assertEquals(34, CountryCodes.dialCode("es"))
        assertEquals(1, CountryCodes.dialCode("US"))
        assertEquals(351, CountryCodes.dialCode("PT"))
        assertNull(CountryCodes.dialCode("ZZ"))
    }

    @Test
    fun `compone el numero con el prefijo del pais elegido`() {
        assertEquals("+5511900000000", CountryCodes.compose("BR", "(11) 90000-0000"))
        assertEquals("+447700900000", CountryCodes.compose("GB", "07700 900000"))
        // Si escribe el número entero con «+», manda lo que escribió.
        assertEquals("+34600000000", CountryCodes.compose("BR", "+34 600 000 000"))
    }

    @Test
    fun `separa un numero guardado en pais y numero nacional`() {
        assertEquals("BR" to "11900000000", CountryCodes.split("+55 11 90000-0000"))
        assertEquals("ES" to "600000000", CountryCodes.split("+34600000000", "BR"))
        // +1 es de varios países: se queda con el preferido si encaja, si no con el principal.
        assertEquals("CA" to "4165550000", CountryCodes.split("+14165550000", "CA"))
        assertEquals("US" to "4165550000", CountryCodes.split("+14165550000", "ES"))
        assertNull(CountryCodes.split("600000000"))
    }

    @Test
    fun `reconoce lo que se escribe en el cuadro del pais`() {
        val all = CountryCodes.all(Locale("es", "ES"))
        assertEquals("BR", CountryCodes.find("+55", all)?.region)
        assertEquals("VE", CountryCodes.find(" 58 ", all)?.region)
        assertEquals("BR", CountryCodes.find("brasil", all)?.region)
        assertEquals("BR", CountryCodes.find(all.first { it.region == "BR" }.label, all)?.region)
        // La etiqueta corta del cuadro («🇨🇦 +1») mantiene Canadá aunque +1 sea de varios países.
        assertEquals("CA", CountryCodes.find("🇨🇦 +1", all, "CA")?.region)
        assertNull(CountryCodes.find("+999", all))
        assertNull(CountryCodes.find("narnia", all))
        assertNull(CountryCodes.find("", all))
    }

    @Test
    fun `lista de paises completa con bandera y nombre`() {
        val all = CountryCodes.all(Locale("pt", "BR"))
        assertTrue(all.size > 240)
        val brasil = all.first { it.region == "BR" }
        assertEquals("🇧🇷 Brasil +55", brasil.label)
    }
}
