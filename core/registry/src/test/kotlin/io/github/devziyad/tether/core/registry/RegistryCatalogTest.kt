// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.registry

import io.github.devziyad.tether.core.model.Identity
import io.github.devziyad.tether.core.model.IdentityType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RegistryCatalogTest {
    private fun parse(text: String) = RegistryCatalog.parse(text)

    @Test
    fun parsesAndIndexesIdentities() {
        val r =
            parse(
                Fixtures.doc(
                    Fixtures.game("one", sha = Fixtures.SHA_A),
                    Fixtures.game("two", title = Fixtures.TITLE_A),
                ),
            )
        assertEquals(emptyList(), r.warnings)
        assertEquals("test-1", r.catalog.version)
        assertEquals("one", r.catalog.byRomSha1(Fixtures.SHA_A)?.gameId)
        assertEquals("one", r.catalog.byRomSha1(Fixtures.SHA_A.uppercase())?.gameId)
        assertEquals("two", r.catalog.bySwitchTitleId(Fixtures.TITLE_A.uppercase())?.gameId)
        assertEquals("two", r.catalog.byIdentity(Identity(IdentityType.SWITCH_TITLE_ID, Fixtures.TITLE_A))?.gameId)
        assertNull(r.catalog.byRomSha1(Fixtures.SHA_B))
        assertNotNull(r.catalog.byGameId("one"))
    }

    @Test
    fun locationsAreFoundByRunner() {
        val r = parse(Fixtures.doc(Fixtures.game("one", runner = "retroarch"), Fixtures.game("two", runner = "com.x")))
        assertEquals(listOf("one"), r.catalog.locationsForRunner("retroarch").map { it.first.gameId })
        assertEquals(emptyList(), r.catalog.locationsForRunner("nobody"))
    }

    @Test
    fun emptyRegistryIsValid() {
        assertEquals(0, parse(Fixtures.doc()).catalog.games.size)
        assertEquals(0, RegistryCatalog.EMPTY.games.size)
    }

    @Test
    fun malformedDocumentIsRejected() {
        assertFailsWith<RegistryFormatException> { parse("not json") }
        assertFailsWith<RegistryFormatException> { parse("""{"schemaVersion":1}""") }
        assertFailsWith<RegistryFormatException> { parse("[]") }
    }

    @Test
    fun unsupportedSchemaVersionIsRejectedWithAHelpfulMessage() {
        val e = assertFailsWith<RegistryFormatException> { parse(Fixtures.doc(schemaVersion = 2)) }
        assertTrue("update the app" in e.message.orEmpty())
    }

    @Test
    fun unknownFieldsAreIgnoredForForwardCompatibility() {
        val text = """{"schemaVersion":1,"version":"v","future":true,"games":[
            {"gameId":"g","name":"G","extra":1,"locations":[{"runner":"r","format":"f","files":["*"],"more":2}]}]}"""
        assertEquals(1, parse(text).catalog.games.size)
    }

    @Test
    fun badProfilesAreSkippedWithAWarningNotFatal() {
        val bad =
            """{"gameId":"bad","name":"Bad","identities":{"romSha1":["xyz"]},
                "locations":[{"runner":"r","format":"f","files":["*"]}]}"""
        val r = parse(Fixtures.doc(bad, Fixtures.game("good", sha = Fixtures.SHA_A)))
        assertEquals(listOf("good"), r.catalog.games.map { it.gameId })
        assertTrue(r.warnings.single().startsWith("Skipped 'bad'"))
    }

    @Test
    fun duplicateIdsAndIdentitiesAreSkippedFirstWins() {
        val r =
            parse(
                Fixtures.doc(
                    Fixtures.game("a", sha = Fixtures.SHA_A),
                    Fixtures.game("a"),
                    Fixtures.game("b", sha = Fixtures.SHA_A.uppercase()),
                ),
            )
        assertEquals(listOf("a"), r.catalog.games.map { it.gameId })
        assertEquals(2, r.warnings.size)
        assertEquals("a", r.catalog.byRomSha1(Fixtures.SHA_A)?.gameId)
    }

    @Test
    fun steamAndTransformAndCloudFieldsParse() {
        val text = """{"schemaVersion":1,"version":"v","games":[{"gameId":"g","name":"G",
            "identities":{"steamAppId":123},"locations":[{"runner":"r","format":"f","files":["*"]}],
            "transforms":[{"from":"a","to":"b","module":"m@1.0.0"}],
            "steamCloud":{"appId":123,"format":"steam-pc","root":"%GameInstall%","files":["x/*"]}}]}"""
        val g = parse(text).catalog.games.single()
        assertEquals(Identity(IdentityType.STEAM_APP_ID, "123"), g.identityList().single())
        assertEquals("m@1.0.0", g.transforms.single().module)
        assertEquals(123, g.steamCloud?.appId)
    }

    private fun cloudGame(
        id: String,
        name: String,
        appId: Long,
    ) = """{"gameId":"$id","name":"$name","identities":{"steamAppId":$appId},
        "locations":[{"runner":"r","format":"f","files":["*"]}],
        "steamCloud":{"appId":$appId,"format":"steam-pc","root":"%Root%$name/","files":["user?.dat"]}}"""

    private val searchable =
        """{"schemaVersion":1,"version":"v","games":[
            ${cloudGame("a", "Example Quest", 1)},
            ${cloudGame("b", "The Other Example", 2)},
            ${cloudGame("c", "Unrelated", 3)},
            {"gameId":"d","name":"Example Without Mapping","locations":[{"runner":"r","format":"f","files":["*"]}]}]}"""

    @Test
    fun searchFindsMappedGamesByNameIgnoringCaseAndPutsPrefixMatchesFirst() {
        val found = parse(searchable).catalog.searchSteam("  EXAMPLE ")
        assertEquals(listOf("Example Quest", "The Other Example"), found.map { it.name })
        assertEquals("%Root%Example Quest/", found.first().cloud.root)
        assertEquals(emptyList(), parse(searchable).catalog.searchSteam("   "))
        assertEquals(emptyList(), parse(searchable).catalog.searchSteam("nothing like it"))
    }

    @Test
    fun aRequestIsFoundByItsSteamAppIdAndOnlyGitHubLinksAreKept() {
        val text =
            """{"schemaVersion":1,"version":"v","games":[],"requests":[
            {"steamAppId":10,"name":"Wanted","issue":"https://github.com/devZiyad/tether-registry/issues/7"},
            {"steamAppId":11,"name":"Busy","issue":"https://github.com/devZiyad/tether-registry/issues/8",
             "state":"in-progress"},
            {"steamAppId":12,"name":"Bad","issue":"http://example.org/phish"},
            {"steamAppId":0,"name":"NoId","issue":"https://github.com/devZiyad/tether-registry/issues/9"}]}"""
        val parsed = parse(text)
        val catalog = parsed.catalog
        assertEquals("Wanted", catalog.requestFor(10)?.name)
        assertEquals(GameRequest.STATE_REQUESTED, catalog.requestFor(10)?.state)
        assertEquals(GameRequest.STATE_IN_PROGRESS, catalog.requestFor(11)?.state)
        assertNull(catalog.requestFor(12))
        assertNull(catalog.requestFor(0))
        assertEquals(2, parsed.warnings.size)
    }

    @Test
    fun aSteamMappingTiedToAConsoleFormatIsIgnored() {
        val text = """{"schemaVersion":1,"version":"v","games":[{"gameId":"g","name":"G",
            "locations":[{"runner":"r","format":"console-fmt","files":["*"]}],
            "steamCloud":{"appId":5,"format":"console-fmt","root":"%Root%G/","files":["user?.dat"]}}]}"""
        val parsed = parse(text)
        assertNull(parsed.catalog.byGameId("g")?.steamCloud)
        assertEquals(emptyList(), parsed.catalog.searchSteam("G"))
        assertTrue(parsed.warnings.single().contains("not a PC format"))
    }

    @Test
    fun aRegistryWithoutRequestsStillParses() {
        assertNull(parse(Fixtures.doc()).catalog.requestFor(1))
    }

    @Test
    fun theRequestLinkIsPrefilledAndEncoded() {
        val url = GameRequestLink.newRequest("Hollow Knight & Co", 367520)
        assertTrue(url.startsWith("https://github.com/devZiyad/tether-registry/issues/new?template=game-request.yml"))
        assertTrue("game_name=Hollow+Knight+%26+Co" in url, url)
        assertTrue("steam_app_id=367520" in url, url)
        assertTrue("steam_app_id" !in GameRequestLink.newRequest("No id", null))
    }
}
