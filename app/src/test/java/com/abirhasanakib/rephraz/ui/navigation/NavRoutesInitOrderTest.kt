// app/src/test/java/com/abirhasanakib/rephraz/ui/navigation/NavRoutesInitOrderTest.kt
package com.abirhasanakib.rephraz.ui.navigation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

/**
 * Regression test proving that circular class-initialization traps cannot recur:
 * 1. Loading any [NavRoutes] nested `data object` (especially [NavRoutes.Home]) in a fresh
 *    classloader BEFORE [NavRoutes.bottomBarRoutes] must never throw
 *    [ExceptionInInitializerError] / [NullPointerException].
 * 2. Loading [com.abirhasanakib.rephraz.ui.theme.RephrazTextStyles] in a fresh classloader
 *    BEFORE [com.abirhasanakib.rephraz.ui.theme.AppTypography] (`TypeKt`) must never throw
 *    [ExceptionInInitializerError] / [NullPointerException].
 */
class NavRoutesInitOrderTest {

    /**
     * Child-first [ClassLoader] that redefines classes matching [shouldIsolate] from their
     * compiled `.class` bytes on the classpath, guaranteeing an uninitialized `<clinit>` state
     * independent of any prior tests in the same JVM.
     */
    private class FreshClassLoader(
        parent: ClassLoader,
        private val shouldIsolate: (String) -> Boolean
    ) : ClassLoader(parent) {

        override fun loadClass(name: String, resolve: Boolean): Class<*> {
            synchronized(this) {
                findLoadedClass(name)?.let { return it }
                if (shouldIsolate(name)) {
                    val resourcePath = name.replace('.', '/') + ".class"
                    val bytes = parent.getResourceAsStream(resourcePath)?.use { it.readBytes() }
                        ?: throw ClassNotFoundException("Could not find class bytes for $name at $resourcePath")
                    val defined = defineClass(name, bytes, 0, bytes.size)
                    if (resolve) resolveClass(defined)
                    return defined
                }
                return super.loadClass(name, resolve)
            }
        }
    }

    private fun newNavRoutesClassLoader(): ClassLoader = FreshClassLoader(
        parent = this::class.java.classLoader!!,
        shouldIsolate = { it == "com.abirhasanakib.rephraz.ui.navigation.NavRoutes" || it.startsWith("com.abirhasanakib.rephraz.ui.navigation.NavRoutes$") }
    )

    private fun newTypeClassLoader(): ClassLoader = FreshClassLoader(
        parent = this::class.java.classLoader!!,
        shouldIsolate = {
            it == "com.abirhasanakib.rephraz.ui.theme.RephrazTextStyles" ||
                it.startsWith("com.abirhasanakib.rephraz.ui.theme.RephrazTextStyles$") ||
                it == "com.abirhasanakib.rephraz.ui.theme.TypeKt" ||
                it.startsWith("com.abirhasanakib.rephraz.ui.theme.TypeKt$")
        }
    )

    private fun assertSubclassFirstThenBottomBarRoutes(subclassName: String, expectedRoute: String) {
        val cl = newNavRoutesClassLoader()

        // Step 1: Touch the nested data object subclass FIRST in a completely fresh classloader
        val subClass = Class.forName(
            "com.abirhasanakib.rephraz.ui.navigation.NavRoutes\$$subclassName",
            true,
            cl
        )
        val instance = subClass.getField("INSTANCE").get(null)
        assertNotNull("NavRoutes.$subclassName.INSTANCE must not be null", instance)
        val actualRoute = subClass.getMethod("getRoute").invoke(instance) as String
        assertEquals(expectedRoute, actualRoute)

        // Step 2: Only THEN read NavRoutes.bottomBarRoutes
        val navRoutesClass = Class.forName(
            "com.abirhasanakib.rephraz.ui.navigation.NavRoutes",
            true,
            cl
        )
        val companion = navRoutesClass.getField("Companion").get(null)
        @Suppress("UNCHECKED_CAST")
        val bottomBarRoutes = companion.javaClass
            .getMethod("getBottomBarRoutes")
            .invoke(companion) as Set<String>

        assertEquals(
            setOf("home", "commands", "keys", "settings"),
            bottomBarRoutes
        )
    }

    @Test
    fun navRoutes_homeInitializedFirst_thenBottomBarRoutes_doesNotCrash() {
        assertSubclassFirstThenBottomBarRoutes("Home", "home")
    }

    @Test
    fun navRoutes_allNestedDestinationsInitializedFirst_doNotCrash() {
        val destinations = listOf(
            "Home" to "home",
            "Commands" to "commands",
            "Keys" to "keys",
            "Settings" to "settings",
            "Onboarding" to "onboarding",
            "OnboardingStep2" to "onboarding_step2",
            "History" to "history",
            "AddSnippet" to "add_snippet?snippetId={snippetId}"
        )
        for ((name, expectedRoute) in destinations) {
            assertSubclassFirstThenBottomBarRoutes(name, expectedRoute)
        }
    }

    @Test
    fun navRoutes_bottomBarRoutesInitializedFirst_thenHome_doesNotCrash() {
        val cl = newNavRoutesClassLoader()
        val navRoutesClass = Class.forName(
            "com.abirhasanakib.rephraz.ui.navigation.NavRoutes",
            true,
            cl
        )
        val companion = navRoutesClass.getField("Companion").get(null)
        @Suppress("UNCHECKED_CAST")
        val bottomBarRoutes = companion.javaClass
            .getMethod("getBottomBarRoutes")
            .invoke(companion) as Set<String>
        assertEquals(setOf("home", "commands", "keys", "settings"), bottomBarRoutes)

        val homeClass = Class.forName(
            "com.abirhasanakib.rephraz.ui.navigation.NavRoutes\$Home",
            true,
            cl
        )
        val homeRoute = homeClass.getMethod("getRoute").invoke(homeClass.getField("INSTANCE").get(null)) as String
        assertEquals("home", homeRoute)
    }

    @Test
    fun typeTokens_rephrazTextStylesInitializedFirst_thenAppTypography_doesNotCrash() {
        val cl = newTypeClassLoader()

        val stylesClass = Class.forName(
            "com.abirhasanakib.rephraz.ui.theme.RephrazTextStyles",
            true,
            cl
        )
        val stylesInstance = stylesClass.getField("INSTANCE").get(null)
        val headlineLg = stylesClass.getMethod("getHeadlineLg").invoke(stylesInstance)
        assertNotNull("RephrazTextStyles.HeadlineLg must not be null", headlineLg)

        val typeKtClass = Class.forName(
            "com.abirhasanakib.rephraz.ui.theme.TypeKt",
            true,
            cl
        )
        val appTypography = typeKtClass.getMethod("getAppTypography").invoke(null)
        assertNotNull("AppTypography must not be null", appTypography)
        val displayLarge = appTypography.javaClass.getMethod("getDisplayLarge").invoke(appTypography)
        assertEquals(headlineLg, displayLarge)
    }
}
