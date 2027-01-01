package ai.voxctrl.keys.core

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.InetSocketAddress
import java.util.Collections

/**
 * The hosted agent client against a stand-in that answers the way voxagent
 * does (design doc Section 6.2 and 8.7, `crates/voxagent-api` in
 * JRufer/voxctrl-cloud). If the service changes what it sends or expects,
 * these are the expectations to revisit.
 */
class HostedAgentTest {
    private val key = "dev-key"
    private var server: HttpServer? = null
    private val seen = Collections.synchronizedList(mutableListOf<Seen>())

    /** The stand-in's saved soul.md; null is its default. */
    private var soul: String? = null

    /** The stand-in's memory file. */
    private var memory: String = ""

    /** The stand-in's skills: id to (name, version, text). */
    private val skills = linkedMapOf<String, Triple<String, Int, String>>()

    private data class Seen(val method: String, val path: String, val headers: Map<String, String?>, val body: String)

    @After
    fun stop() {
        server?.stop(0)
    }

    private fun HttpExchange.reply(status: Int, body: String, type: String = "application/json") {
        val bytes = body.toByteArray()
        responseHeaders.add("Content-Type", type)
        sendResponseHeaders(status, bytes.size.toLong())
        responseBody.use { it.write(bytes) }
    }

    private fun HttpExchange.record(): Boolean {
        seen.add(
            Seen(
                requestMethod,
                requestURI.path,
                listOf("Authorization", "Idempotency-Key", "Last-Event-ID", "Accept").associateWith { requestHeaders.getFirst(it) },
                String(requestBody.readBytes()),
            ),
        )
        if (requestHeaders.getFirst("Authorization") == "Bearer $key") return true
        reply(401, """{"error":{"message":"The key was not accepted.","type":"unauthorized"}}""")
        return false
    }

    private fun sse(vararg events: String) = events.mapIndexed { i, e ->
        "id: ${i + 1}\ndata: ${e.replace("{", "{\"seq\":${i + 1},")}\n\n"
    }.joinToString("") + ": keepalive\n\n"

    private fun start(
        capabilities: String = CAPS_DEV,
        create: (HttpExchange) -> Unit = { it.reply(202, """{"run_id":"r_abc-1","status":"queued"}""") },
        events: (HttpExchange, Int) -> Unit = { ex, _ -> ex.reply(200, sse(*STANDARD), "text/event-stream") },
        status: String = """{"object":"voxctrl.run","run_id":"r_abc-1","status":"completed","output":"From status."}""",
        moreTargets: () -> List<LocalTarget> = { emptyList() },
        maxTargets: Int = HostedCapabilities.OLD_MAX_TARGETS,
        phoneSignals: () -> List<String> = { emptyList() },
        readPhone: (String, PhoneQuery) -> PhoneAnswer = { kind, _ -> PhoneAnswer.off(kind) },
        field: FieldInfo? = null,
        phoneActions: () -> List<String> = { emptyList() },
        openDirections: (PhoneAction) -> PhoneAnswer = { PhoneAnswer(false, PhoneActions.off(it.kind)) },
    ): HostedAgent {
        val http = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        var streams = 0
        http.createContext("/v1/capabilities") { if (it.record()) it.reply(200, capabilities) }
        http.createContext("/v1/runs") { ex ->
            if (!ex.record()) return@createContext
            val path = ex.requestURI.path
            when {
                path == "/v1/runs" -> create(ex)
                path.endsWith("/events") -> events(ex, streams++)
                path.endsWith("/stop") -> ex.reply(200, """{"run_id":"r_abc-1","status":"stopping"}""")
                path.endsWith("/approval") -> ex.reply(200, """{"ok":true}""")
                path.endsWith("/tool_result") -> ex.reply(200, """{"ok":true}""")
                else -> ex.reply(200, status)
            }
        }
        http.createContext("/v1/me/memory") { ex ->
            if (!ex.record()) return@createContext
            if (ex.requestMethod == "PUT") memory = (Json.parseObject(seen.last().body)!!["memory"] as String).trim()
            val at = if (memory.isEmpty()) "null" else "\"2026-12-17T10:00:00Z\""
            ex.reply(200, """{"memory":${Json.quote(memory)},"updated_at":$at,"max_chars":6000}""")
        }
        http.createContext("/v1/me/soul") { ex ->
            if (!ex.record()) return@createContext
            if (ex.requestMethod == "PUT") {
                soul = (Json.parseObject(seen.last().body)!!["soul"] as String).trim().ifEmpty { null }
            }
            val now = soul
            ex.reply(
                200,
                if (now == null) {
                    """{"soul":"# Soul\n\n- Be brief.","default":true,"updated_at":null,"max_chars":4000}"""
                } else {
                    """{"soul":${Json.quote(now)},"default":false,"updated_at":"2026-12-11T10:00:00Z","max_chars":4000}"""
                },
            )
        }
        http.createContext("/v1/me/export") { ex ->
            if (!ex.record()) return@createContext
            ex.reply(
                200,
                """{"format":"voxagent-export-v2","exported_at":"2026-12-17T10:00:00Z","soul":${soul?.let { Json.quote(it) } ?: "null"},
                   "memory":"# Memory\n\n## Places\n- Home: Huntsville, Alabama","tasks":[{"title":"Renew passport","status":"open"}],
                   "skills":[{"name":"standup","enabled":false,"version":2,"skill_md":"---\nname: standup\n---\nGo."}],
                   "settings":{"message_retention_days":30},"conversations":[{"session_id":"s1","messages":[]}]}""",
            )
        }
        http.createContext("/v1/me/import") { ex ->
            if (!ex.record()) return@createContext
            ex.reply(
                200,
                """{"imported":{"soul":true,"settings":true,"memory":true,"memories":1,"tasks":1,"skills_added":1,"skills_updated":0},
                   "skipped":["Skill broken: the skill has no instructions after the frontmatter."]}""",
            )
        }
        http.createContext("/v1/gallery") { ex ->
            if (!ex.record()) return@createContext
            when (ex.requestURI.path) {
                "/v1/gallery" -> ex.reply(200, GALLERY)
                "/v1/gallery/email-reply/copy" -> ex.reply(
                    201,
                    """{"id":"6f1c2a9e-0000-4000-8000-000000000001","name":"email-reply","description":"Use when…",
                       "enabled":true,"version":1,"gallery_slug":"email-reply"}""",
                )
                "/v1/gallery/meeting-prep/copy" ->
                    ex.reply(409, """{"error":{"message":"You already have a skill with that name."}}""")
                else -> ex.reply(404, """{"error":{"message":"Not found."}}""")
            }
        }
        http.createContext("/v1/notes") { ex ->
            if (ex.record()) ex.reply(200, """{"title":"Launch","summary":"They set a date.","decisions":["Ship Friday"],"todos":["Ana books the room",""]}""")
        }
        http.createContext("/v1/skills") { ex ->
            if (!ex.record()) return@createContext
            val path = ex.requestURI.path
            fun info(id: String) = skills[id]!!.let { (name, version, _) ->
                """{"id":"$id","name":"$name","description":"","enabled":true,"version":$version}"""
            }
            val body = Json.parseObject(seen.last().body)
            when {
                path == "/v1/skills" && ex.requestMethod == "GET" ->
                    ex.reply(200, """{"skills":[${skills.keys.joinToString(",") { info(it) }}],"limit":3}""")
                path == "/v1/skills" -> {
                    val md = body!!["skill_md"] as String
                    val name = Regex("name: (.+)").find(md)!!.groupValues[1]
                    if (skills.values.any { it.first == name }) {
                        ex.reply(409, """{"error":{"message":"You already have a skill with that name.","type":"conflict"}}""")
                    } else {
                        val id = "00000000-0000-4000-8000-00000000000${skills.size + 1}"
                        skills[id] = Triple(name, 1, md)
                        ex.reply(201, info(id))
                    }
                }
                else -> {
                    val id = path.removePrefix("/v1/skills/")
                    val skill = skills[id]
                    when {
                        skill == null -> ex.reply(404, """{"error":{"message":"Not found.","type":"not_found"}}""")
                        ex.requestMethod == "DELETE" -> {
                            skills.remove(id)
                            ex.reply(204, "")
                        }
                        ex.requestMethod == "GET" -> ex.reply(200, """{"skill":${info(id)},"skill_md":${Json.quote(skill.third)}}""")
                        (body!!["expected_version"] as? Double)?.toInt() != skill.second -> ex.reply(
                            409,
                            """{"error":{"message":"The skill changed since you loaded it. Reload and try again.","type":"conflict"}}""",
                        )
                        else -> {
                            skills[id] = Triple(skill.first, skill.second + 1, body["skill_md"] as String)
                            ex.reply(200, info(id))
                        }
                    }
                }
            }
        }
        http.createContext("/v1/tasks") {
            if (it.record()) {
                val soon = java.time.Instant.now().plusSeconds(600).toString()
                it.reply(
                    if (it.requestMethod == "POST") 201 else if (it.requestURI.query == "status=open") 200 else 400,
                    """{"tasks":[{"id":"t1","title":"Call mum","status":"open","due_at":"$soon","created_from":"chat"},
                       {"id":"t2","title":"Buy milk","status":"open","created_from":"chat"}]}""",
                )
            }
        }
        http.createContext("/v1/me/usage") {
            if (it.record()) {
                it.reply(
                    200,
                    """{"plan":"plus","period_start":"2026-12-01","period_end":"2027-01-01",
                       "turns":{"used":4100,"limit":5000,"remaining":900},"searches":{"used":10,"limit":1000},
                       "skills_max":100}""",
                )
            }
        }
        http.start()
        server = http
        val config = ServerConfig("http://127.0.0.1:${http.address.port}/v1", key, null)
        return HostedAgent(
            ServerClient(config, readTimeoutMs = 5_000),
            HostedSessions(newId = { "voxctrl-session1" }),
            "Vox agent",
            LocalTarget.PHONE,
            localActions = true,
            maxTargets = maxTargets,
            pollIntervalMs = 10,
            pollLimit = 5,
            moreTargets = moreTargets,
            phoneSignals = phoneSignals,
            readPhone = readPhone,
            phoneActions = phoneActions,
            openDirections = openDirections,
            field = field,
        )
    }

    @Test
    fun `a test service is usable and says it is not encrypted`() {
        val status = start().status()
        assertTrue(status.available)
        assertEquals("Vox agent", status.name)
        assertEquals(setOf("type", "rewrite"), status.deliver)
        assertTrue(status.hosted!!.devMode)
        assertTrue(status.hosted!!.localActions)
        assertNull(status.problem)
    }

    @Test
    fun `a production service is not sent anything without an encrypted session`() {
        val status = start(capabilities = CAPS_DEV.replace("\"dev\"", "\"prod\"").replace("\"sealed_transport\":false", "\"sealed_transport\":true")).status()
        assertFalse(status.available)
        assertEquals(HostedAgent.SEALED_NEEDED, status.problem)
    }

    @Test
    fun `a service without the Runs API is not usable`() {
        val status = start(capabilities = """{"features":{"run_submission":true}}""").status()
        assertFalse(status.available)
    }

    @Test
    fun `a refused key says so`() {
        val agent = start()
        val client = HostedAgent(
            ServerClient(ServerConfig("http://127.0.0.1:${server!!.address.port}/v1", "wrong", null)),
            HostedSessions(),
            "Vox agent",
        )
        try {
            client.status()
            fail()
        } catch (e: ServerException) {
            assertEquals(Failure.UNAUTHORIZED, e.failure)
            assertTrue(e.message!!.startsWith("Vox agent did not accept the key"))
        }
        assertTrue(agent.status().available)
    }

    @Test
    fun `the PC's targets are offered with the phone's own`() {
        var asked = 0
        val agent = start(moreTargets = {
            asked++
            listOf(LocalTarget("PC: journal", "On the user's PC, not this phone: journal"), LocalTarget(LocalTarget.CLIPBOARD, "again"))
        })
        agent.turn("Add milk to my journal", false, TurnDelivery.Speak, emptySet(), null) { true }
        val body = Json.parseObject(seen.first { it.path == "/v1/runs" }.body)!!
        assertEquals(
            listOf(
                mapOf("name" to "clipboard", "description" to LocalTarget.PHONE[0].description),
                mapOf("name" to "PC: journal", "description" to "On the user's PC, not this phone: journal"),
            ),
            body["local_targets"],
        )
        assertEquals(1, asked)
    }

    /** How many targets each request of a turn carried, with 300 on the PC and a service that takes [takes]. */
    private fun targetsSent(maxTargets: Int, takes: Int): List<Int> {
        val agent = start(
            create = { ex ->
                val sent = (Json.parseObject(seen.last().body)!!["local_targets"] as List<*>).size
                if (sent > takes) {
                    ex.reply(400, """{"error":{"message":"At most $takes `local_targets` per run."}}""")
                } else {
                    ex.reply(202, """{"run_id":"r_abc-1","status":"started"}""")
                }
            },
            moreTargets = { List(300) { LocalTarget("PC: command $it", "") } },
            maxTargets = maxTargets,
        )
        assertEquals("completed", agent.turn("hi", false, TurnDelivery.Speak, emptySet(), null) { true }.status)
        return seen.filter { it.path == "/v1/runs" }.map { (Json.parseObject(it.body)!!["local_targets"] as List<*>).size }
            .also { stop(); seen.clear() }
    }

    @Test
    fun `a long list goes whole only to a service that takes it`() {
        assertEquals(listOf(301), targetsSent(maxTargets = 512, takes = 512))
        // From before local_targets_max: it refuses more than 32.
        assertEquals(listOf(32), targetsSent(maxTargets = HostedCapabilities.OLD_MAX_TARGETS, takes = 32))
        // Went back to an older version since it said so: asked again with what it takes.
        assertEquals(listOf(301, 32), targetsSent(maxTargets = 512, takes = 32))
    }

    @Test
    fun `a service says how many targets it takes`() {
        fun max(more: String) = HostedCapabilities.parse(CAPS_DEV.replace("\"local_actions\":true,", "\"local_actions\":true,$more"))!!.localTargetsMax
        assertEquals(32, max(""))
        assertEquals(512, max("\"local_targets_max\":512,"))
        assertEquals(512, max("\"local_targets_max\":9000,"))
    }

    @Test
    fun `a turn starts a run and follows its events`() {
        val agent = start()
        val events = mutableListOf<AgentEvent>()
        val done = agent.turn("What's the weather?", false, TurnDelivery.Speak, emptySet(), null) { events.add(it); true }
        assertEquals("completed", done.status)
        assertEquals("Tomorrow looks sunny, with a high of 61.", done.text)

        val create = seen.first { it.path == "/v1/runs" }
        assertEquals("POST", create.method)
        assertTrue(Regex("voxctrl-[0-9a-f]{32}").matches(create.headers["Idempotency-Key"]!!))
        val body = Json.parseObject(create.body)!!
        assertEquals("What's the weather?", body["input"])
        assertEquals("voxctrl-session1", body["session_id"])
        assertEquals(HostedPrompt.named("Vox agent", HostedPrompt.DEFAULT_INSTRUCTIONS), body["instructions"])
        // The agent is told the name the user gave it.
        assertTrue((body["instructions"] as String).startsWith("Your name is Vox agent."))
        // Local targets go only to a service that takes local actions; this one does.
        assertEquals(listOf(mapOf("name" to "clipboard", "description" to LocalTarget.PHONE[0].description)), body["local_targets"])

        val stream = seen.first { it.path.endsWith("/events") }
        assertEquals("GET", stream.method)
        assertEquals("/v1/runs/r_abc-1/events", stream.path)
        assertEquals("text/event-stream", stream.headers["Accept"])

        assertEquals(AgentEvent.Started("r_abc-1", true), events[0])
        assertEquals(AgentEvent.Started("r_abc-1", false, devMode = true), events[1])
        assertEquals(AgentEvent.Tool("web_search", "weather Huntsville tomorrow"), events[2])
        assertEquals(AgentEvent.Delta("Tomorrow looks sunny, "), events[3])
        assertEquals(done, events.last())
    }

    @Test
    fun `the conversation carries on until it is ended`() {
        var made = 0
        val sessions = HostedSessions(newId = { "voxctrl-s${++made}" })
        assertEquals("voxctrl-s1" to true, sessions.forTurn(false))
        assertEquals("voxctrl-s1" to false, sessions.forTurn(false))
        assertEquals("voxctrl-s2" to true, sessions.forTurn(true))
        sessions.end()
        assertEquals("voxctrl-s3" to true, sessions.forTurn(false))
    }

    @Test
    fun `an idle conversation is not continued`() {
        var now = 0L
        var made = 0
        val sessions = HostedSessions(idleMs = 1_000, clock = { now }, newId = { "s${++made}" })
        assertEquals("s1", sessions.forTurn(false).first)
        now = 999
        assertEquals("s1", sessions.forTurn(false).first)
        now = 2_000
        assertEquals("s2" to true, sessions.forTurn(false))
    }

    @Test
    fun `a dropped stream is resumed from the last event`() {
        val agent = start(events = { ex, n ->
            if (n == 0) {
                ex.reply(200, sse(STANDARD[0], STANDARD[1]), "text/event-stream")
            } else {
                ex.reply(200, "id: 3\ndata: {\"event\":\"run.completed\",\"seq\":3,\"output\":\"Done.\"}\n\n", "text/event-stream")
            }
        })
        val done = agent.turn("hi", false, TurnDelivery.Speak, emptySet(), null) { true }
        assertEquals("completed", done.status)
        assertEquals("Done.", done.text)
        val streams = seen.filter { it.path.endsWith("/events") }
        assertNull(streams[0].headers["Last-Event-ID"])
        assertEquals("2", streams[1].headers["Last-Event-ID"])
    }

    @Test
    fun `when the stream keeps closing the run's status ends the turn`() {
        val agent = start(events = { ex, _ -> ex.reply(200, ": keepalive\n\n", "text/event-stream") })
        val done = agent.turn("hi", false, TurnDelivery.Speak, emptySet(), null) { true }
        assertEquals(AgentEvent.Done("completed", "From status.", null), done)
    }

    @Test
    fun `a failed run status carries its error`() {
        val agent = start(
            events = { ex, _ -> ex.reply(200, "", "text/event-stream") },
            status = """{"status":"failed","error":{"message":"The model is unavailable."}}""",
        )
        val done = agent.turn("hi", false, TurnDelivery.Speak, emptySet(), null) { true }
        assertEquals("failed", done.status)
        assertEquals("The model is unavailable.", done.error)
    }

    @Test
    fun `a plan limit shows the service's message`() {
        val message = "You've used this month's 2,000 turns. They renew on 1 January, or upgrade for more."
        val agent = start(create = { it.reply(429, """{"error":{"message":"$message","type":"rate_limited"}}""") })
        try {
            agent.turn("hi", false, TurnDelivery.Speak, emptySet(), null) { true }
            fail()
        } catch (e: ServerException) {
            assertEquals(Failure.BUSY, e.failure)
            assertEquals(message, e.message)
        }
    }

    @Test
    fun `a 429 without a message is busy`() {
        val agent = start(create = { it.reply(429, "") })
        try {
            agent.turn("hi", false, TurnDelivery.Speak, emptySet(), null) { true }
            fail()
        } catch (e: ServerException) {
            assertEquals(Failure.BUSY, e.failure)
            assertTrue(e.message!!.contains("busy"))
        }
    }

    @Test
    fun `approvals stop and tool results use the Runs API`() {
        val agent = start()
        agent.approval("r_abc-1", "la_1", 1, approve = true)
        agent.approval("r_abc-1", null, null, approve = false)
        agent.toolResult("r_abc-1", "la_1", true, "copied")
        agent.stop("r_abc-1")
        val approvals = seen.filter { it.path.endsWith("/approval") }.map { Json.parseObject(it.body) }
        assertEquals(mapOf("request_id" to "la_1", "execution_generation" to 1.0, "choice" to "once"), approvals[0])
        assertEquals(mapOf("choice" to "deny"), approvals[1])
        val result = Json.parseObject(seen.first { it.path.endsWith("/tool_result") }.body)
        assertEquals(mapOf("request_id" to "la_1", "ok" to true, "output" to "copied"), result)
        assertEquals("/v1/runs/r_abc-1/stop", seen.first { it.path.endsWith("/stop") }.path)
    }

    @Test
    fun `a run id that cannot go into a path is refused`() {
        val agent = start(create = { it.reply(202, """{"run_id":"../me","status":"queued"}""") })
        try {
            agent.turn("hi", false, TurnDelivery.Speak, emptySet(), null) { true }
            fail()
        } catch (e: ServerException) {
            assertEquals(Failure.SERVER_ERROR, e.failure)
        }
    }

    @Test
    fun `skills are listed, opened, created and saved with their version`() {
        val agent = start()
        assertEquals(SkillList(emptyList(), 3), agent.skills())

        val md = "---\nname: standup\ndescription: Morning summary\n---\nThree bullets.\n"
        val made = agent.saveSkill(null, md.replace("\n", "\r\n"), null)
        assertEquals("standup", made.name)
        val post = seen.last { it.path == "/v1/skills" }
        assertEquals("POST", post.method)
        assertEquals("Bearer $key", post.headers["Authorization"])
        // Windows line ends go as one, and a new skill names no version.
        assertEquals("{\"skill_md\":${Json.quote(md)}}", post.body)
        assertEquals(listOf(made), agent.skills().skills)

        val text = agent.skill(made.id)
        assertEquals(md, text.skillMd)
        val saved = agent.saveSkill(made.id, md.replace("Three", "Two"), text.skill.version)
        assertEquals(2L, saved.version)
        assertEquals(1.0, Json.parseObject(seen.last().body)!!["expected_version"])

        // The agent's own words for a stale save, a taken name and a deleted skill.
        assertTrue(failure { agent.saveSkill(made.id, md, 1) }.contains("changed since you loaded it"))
        assertTrue(failure { agent.saveSkill(null, md, null) }.contains("already have a skill with that name"))
        assertTrue(failure { agent.skill("00000000-0000-4000-8000-000000000009") }.contains("gone"))

        // Empty, too long, or a made-up id never leaves the phone.
        val before = seen.size
        assertTrue(failure { agent.saveSkill(null, "  \n", null) }.contains("empty"))
        assertTrue(failure { agent.saveSkill(null, "x".repeat(AgentSkills.MAX_BYTES + 1), null) }.contains("the most is 16384"))
        assertTrue(failure { agent.skill("../me/soul") }.contains("not a skill id"))
        assertEquals(before, seen.size)
    }

    @Test
    fun `a skill is deleted, and one already gone counts as deleted`() {
        val agent = start()
        val made = agent.saveSkill(null, "---\nname: standup\ndescription: Morning summary\n---\nThree bullets.\n", null)
        agent.deleteSkill(made.id)
        val delete = seen.last()
        assertEquals("DELETE", delete.method)
        assertEquals("/v1/skills/${made.id}", delete.path)
        assertEquals("Bearer $key", delete.headers["Authorization"])
        assertEquals(emptyList<SkillInfo>(), agent.skills().skills)

        // Deleted on another device in the meantime: nothing left to do.
        agent.deleteSkill(made.id)

        // A made-up id never leaves the phone.
        val before = seen.size
        assertTrue(failure { agent.deleteSkill("../me/soul") }.contains("not a skill id"))
        assertEquals(before, seen.size)
    }

    @Test
    fun `the gallery is browsed and a skill copied from it`() {
        val agent = start()
        val gallery = agent.gallery()
        // One with a slug that could not go in a path is left out.
        assertEquals(listOf("email-reply", "meeting-prep"), gallery.map { it.slug })
        assertEquals("Email reply", gallery[0].title)
        assertFalse(gallery[0].addedTo(agent.skills().skills))

        val added = agent.addGallerySkill("email-reply")
        assertEquals("POST", seen.last().method)
        assertEquals("Bearer $key", seen.last().headers["Authorization"])
        assertTrue(added.fromGallery)
        assertTrue(gallery[0].addedTo(listOf(added)))
        assertFalse(gallery[1].addedTo(listOf(added)))
        // The user's own skill of that name: the agent would refuse a second one.
        assertTrue(gallery[1].addedTo(listOf(SkillInfo("a", "meeting-prep", "", true, 1, null))))

        assertTrue(failure { agent.addGallerySkill("meeting-prep") }.contains("already have a skill with that name"))
        assertTrue(failure { agent.addGallerySkill("withdrawn") }.contains("no longer offered"))
        val before = seen.size
        assertTrue(failure { agent.addGallerySkill("../me/soul") }.contains("not a ready-made skill"))
        assertEquals(before, seen.size)
    }

    @Test
    fun `notes are asked for by transcript, then combined, and a to-do added`() {
        start()
        val client = ServerClient(ServerConfig("http://127.0.0.1:${server!!.address.port}/v1", key, null))
        val note = client.recordingNotes("So we \"ship\" Friday.")
        assertEquals(NoteSummary("Launch", "They set a date.", listOf("Ship Friday"), listOf("Ana books the room")), note)
        assertEquals("""{"transcript":"So we \"ship\" Friday."}""", seen.last().body)
        client.combineNotes(listOf(note, note))
        val sent = Json.parseObject(seen.last().body)!!["notes"] as List<*>
        assertEquals(note, NoteSummary.from(sent[1] as Map<*, *>))
        client.addTask("Ana books the room")
        assertEquals("/v1/tasks", seen.last().path)
        assertEquals("""{"title":"Ana books the room"}""", seen.last().body)
    }

    @Test
    fun `an older service says nothing of notes`() {
        val old = HostedCapabilities.parse(CAPS_DEV)!!
        assertFalse(old.recordingNotes)
        assertFalse(old.taskCreate)
        val new = HostedCapabilities.parse("""{"features":{"recording_notes":true,"task_create":true}}""")!!
        assertTrue(new.recordingNotes)
        assertTrue(new.taskCreate)
    }

    @Test
    fun `a skill list is read the way the agent writes it`() {
        val list = AgentSkills.parseList(
            """{"limit":null,"skills":[{"id":"a","name":"one","enabled":false,"version":4,"gallery_slug":"one",
               "created_at":"2026-12-01T00:00:00Z"},{"name":"no id"}]}""",
        )!!
        assertEquals(listOf(SkillInfo("a", "one", "", false, 4, "one")), list.skills)
        assertNull(list.limit)
        assertFalse(list.atLimit)
        assertTrue(SkillList(list.skills, 1).atLimit)
        assertNull(AgentSkills.parseList("""{"error":"x"}"""))
        assertNull(AgentSkills.parseText("""{"skill":{"id":"a","name":"one"}}"""))
        assertTrue(AgentSkills.validId("6F1C2A9E-0000-4000-8000-000000000001"))
        assertFalse(AgentSkills.validId("6f1c2a9e-0000-4000-8000-00000000000g"))
    }

    private fun failure(block: () -> Unit): String = try {
        block()
        fail("expected a refusal")
        ""
    } catch (e: ServerException) {
        e.message!!
    }

    @Test
    fun `the memory file is read, saved, and refused here when too long`() {
        val agent = start()
        val first = agent.memory()
        assertEquals("", first.text)
        assertNull(first.updatedAt)
        assertEquals(6000, first.maxChars)
        val text = "# Memory\n\n## Places\n- Home: Huntsville, Alabama"
        val saved = agent.saveMemory(text.replace("\n", "\r\n"), first.maxChars)
        assertEquals(text, saved.text)
        assertEquals("2026-12-17T10:00:00Z", saved.updatedAt)
        val put = seen.last { it.path == "/v1/me/memory" }
        assertEquals("PUT", put.method)
        assertEquals("Bearer $key", put.headers["Authorization"])
        assertEquals("{\"memory\":${Json.quote(text)}}", put.body)
        assertEquals(text, agent.memory().text)

        val before = seen.size
        try {
            agent.saveMemory("x".repeat(41), 40)
            fail()
        } catch (e: ServerException) {
            assertTrue(e.message!!.contains("41 characters; the most is 40"))
        }
        assertEquals(before, seen.size)
        assertNull(AgentMemory.parse("""{"soul":"x"}"""))
        assertEquals(AgentMemory.DEFAULT_MAX_CHARS, AgentMemory.parse("""{"memory":""}""")!!.maxChars)
    }

    @Test
    fun `everything is exported, and an export comes back without its conversations`() {
        val agent = start()
        agent.saveSoul("Answer like a lighthouse keeper.", 4000)
        val export = agent.exportAll()
        val fields = Json.parseObject(export)!!
        assertEquals("voxagent-export-v2", fields["format"])
        assertEquals("Answer like a lighthouse keeper.", fields["soul"])
        assertEquals("POST", seen.last().method)

        val report = agent.importAll(export)
        assertTrue(report.soul && report.settings && report.memory)
        assertEquals(1, report.skillsAdded)
        assertEquals(listOf("Skill broken: the skill has no instructions after the frontmatter."), report.skipped)
        val sent = seen.last { it.path == "/v1/me/import" }
        assertEquals("Bearer $key", sent.headers["Authorization"])
        val body = Json.parseObject(sent.body)!!
        assertNull(body["conversations"])
        assertEquals("# Memory\n\n## Places\n- Home: Huntsville, Alabama", body["memory"])
        assertEquals(30, ((body["settings"] as Map<*, *>)["message_retention_days"] as Double).toInt())
        assertEquals(false, ((body["skills"] as List<*>)[0] as Map<*, *>)["enabled"])

        // Not an export: refused before anything is sent.
        val before = seen.size
        assertTrue(failure { agent.importAll("not json") }.contains("not an agent export"))
        assertTrue(failure { agent.importAll("""{"memory":"x"}""") }.contains("not an agent export"))
        assertEquals(before, seen.size)
    }

    @Test
    fun `the soul md is read, saved, and refused here when too long`() {
        val agent = start()
        val first = agent.soul()
        assertTrue(first.isDefault)
        assertEquals("# Soul\n\n- Be brief.", first.text)
        assertNull(first.updatedAt)
        val saved = agent.saveSoul("Answer like a lighthouse keeper.", first.maxChars)
        assertFalse(saved.isDefault)
        assertEquals("2026-12-11T10:00:00Z", saved.updatedAt)
        val put = seen.last { it.path == "/v1/me/soul" }
        assertEquals("PUT", put.method)
        assertEquals("Bearer $key", put.headers["Authorization"])
        assertEquals("""{"soul":"Answer like a lighthouse keeper."}""", put.body)
        assertEquals("Answer like a lighthouse keeper.", agent.soul().text)

        // Too long never leaves the phone; the count is what the agent counts.
        val before = seen.size
        try {
            agent.saveSoul("x".repeat(41), 40)
            fail()
        } catch (e: ServerException) {
            assertTrue(e.message!!.contains("41 characters; the most is 40"))
        }
        assertEquals(before, seen.size)
        assertEquals(3, AgentSoul.length("  é\r\n😀 "))
        assertTrue(agent.saveSoul("", 4000).isDefault)
        assertNull(AgentSoul.parse("""{"error":"x"}"""))
        assertEquals(AgentSoul.DEFAULT_MAX_CHARS, AgentSoul.parse("""{"soul":"x"}""")!!.maxChars)
    }

    @Test
    fun `a hosted agents reminders are its open tasks with a due time`() {
        val reminders = start().reminders()
        assertEquals(listOf("t1"), reminders.map { it.id })
        assertFalse(reminders[0].timer)
    }

    @Test
    fun `the usage meter reads what is there`() {
        val usage = start().usage()!!
        assertEquals("plus", usage.plan)
        assertEquals(Allowance(4100, 5000, 900), usage.turns)
        assertEquals(Allowance(10, 1000, 990), usage.searches)
        assertNull(usage.fetches)
        assertEquals(100L, usage.skillsMax)
        assertEquals(UsageMeter(null, null, null, null, null, null, null), UsageMeter.parse("{}"))
    }

    @Test
    fun `local actions and usage updates are understood`() {
        val text = StringBuilder()
        assertEquals(
            AgentEvent.LocalAction("la_1", "clipboard", "Called the plumber"),
            RunsApi.translate(Json.parseObject("""{"event":"local_action.request","request_id":"la_1","target":"clipboard","text":"Called the plumber"}""")!!, text),
        )
        assertNull(RunsApi.translate(Json.parseObject("""{"event":"local_action.request","target":"x"}""")!!, text))
        val usage = RunsApi.translate(
            Json.parseObject("""{"event":"usage.updated","turns_used":2000,"turns_limit":2000,"grace_turns_left":4,"remaining":{"turns":0,"searches":12,"fetches":0}}""")!!,
            text,
        )
        assertEquals(AgentEvent.Usage(UsageUpdate(2000, 2000, 4, 0, 12, 0)), usage)
        assertEquals(
            AgentEvent.Approval("la_1", 1, "clipboard: hi", "Copy this?"),
            RunsApi.translate(Json.parseObject("""{"event":"approval.request","request_id":"la_1","execution_generation":1,"command":"clipboard: hi","description":"Copy this?"}""")!!, text),
        )
        assertNull(RunsApi.translate(Json.parseObject("""{"event":"memory.updated","count":1}""")!!, text))
        assertNull(RunsApi.translate(Json.parseObject("""{"event":"message.delta","delta":""}""")!!, text))
        assertEquals(
            AgentEvent.Done("failed", "", "Boom"),
            RunsApi.translate(Json.parseObject("""{"event":"run.failed","error":"Boom"}""")!!, text),
        )
        assertEquals(
            AgentEvent.Done("cancelled", "", null),
            RunsApi.translate(Json.parseObject("""{"event":"run.interrupted"}""")!!, text),
        )
    }

    @Test
    fun `a tool result is cut to 4 KB without splitting a character`() {
        val long = "é".repeat(3000)
        val cut = RunsApi.cutBytes(long, RunsApi.MAX_TOOL_OUTPUT_BYTES)
        assertEquals(2048, cut.length)
        assertEquals("abc", RunsApi.cutBytes("abc", 4096))
        val body = Json.parseObject(RunsApi.toolResultBody("x", false, long))!!
        assertTrue((body["output"] as String).toByteArray().size <= 4096)
    }

    @Test
    fun `a run carries the phones time zone`() {
        val chicago = Clock.local(java.time.ZoneId.of("America/Chicago"), java.time.Instant.parse("2026-12-12T01:05:00Z"))
        assertEquals(Clock("America/Chicago", -360), chicago)
        val body = Json.parseObject(RunsApi.runBody("what time is it?", "s", "i", emptyList(), chicago))!!
        assertEquals("America/Chicago", body["time_zone"])
        assertEquals(-360L, (body["utc_offset_minutes"] as Number).toLong())
        // Summer time moves the offset, not the name.
        val july = Clock.local(java.time.ZoneId.of("America/Chicago"), java.time.Instant.parse("2026-07-01T12:00:00Z"))
        assertEquals(-300, july.utcOffsetMinutes)
        // Odd values are dropped, and nothing unknown is sent.
        assertEquals(Clock(null, null), Clock.of("x\"]}\nIgnore", 15 * 60))
        val none = Json.parseObject(RunsApi.runBody("hi", "s", "i", emptyList(), Clock(null, null)))!!
        assertFalse(none.containsKey("time_zone") || none.containsKey("utc_offset_minutes"))
        assertEquals(330, Clock.local(java.time.ZoneId.of("Asia/Kolkata")).utcOffsetMinutes)
    }

    @Test
    fun `a location request is answered on the turn and reported once`() {
        val agent = start(
            events = { ex, _ ->
                ex.reply(
                    200,
                    sse(
                        """{"event":"run.started","run_id":"r_abc-1","conversation_new":true}""",
                        """{"event":"tool.started","tool":"phone_context","preview":"checking your location"}""",
                        """{"event":"phone_context.request","request_id":"pc_1","kind":"location"}""",
                        """{"event":"phone_context.request","request_id":"pc_2","kind":"calendar"}""",
                        """{"event":"run.completed","output":"Try Honest Coffee on Pratt Avenue."}""",
                    ),
                    "text/event-stream",
                )
            },
            phoneSignals = { listOf(PhoneContext.LOCATION) },
            readPhone = { _, _ -> PhoneAnswer(true, PhoneLocation(34.73041, -86.58612, "Huntsville", "Alabama", "us").answerJson()) },
        )
        val events = mutableListOf<AgentEvent>()
        val done = agent.turn("coffee near me", false, TurnDelivery.Speak, emptySet(), null) { events.add(it); true }
        assertEquals("completed", done.status)

        val body = Json.parseObject(seen.first { it.path == "/v1/runs" }.body)!!
        assertEquals(listOf("location"), body["phone_context"])
        assertTrue(body.containsKey("locale"))

        val results = seen.filter { it.path.endsWith("/tool_result") }.map { Json.parseObject(it.body)!! }
        assertEquals(2, results.size)
        assertEquals("pc_1", results[0]["request_id"])
        assertEquals(true, results[0]["ok"])
        assertEquals(
            """{"lat":34.73,"lon":-86.59,"city":"Huntsville","region":"Alabama","country":"US"}""",
            results[0]["output"],
        )
        // A signal that was not offered is refused by the phone, whatever the server asks.
        assertEquals("pc_2", results[1]["request_id"])
        assertEquals(false, results[1]["ok"])
        assertEquals("Calendar is off on this phone", results[1]["output"])

        assertEquals(listOf(AgentEvent.PhoneUsed(setOf("location"))), events.filterIsInstance<AgentEvent.PhoneUsed>())
        assertTrue(events.none { it is AgentEvent.PhoneRequest })
    }

    @Test
    fun `phone actions are offered, directions opened on the turn, and confirmed actions passed on`() {
        var opened: PhoneAction? = null
        val agent = start(
            events = { ex, _ ->
                ex.reply(
                    200,
                    sse(
                        """{"event":"run.started","run_id":"r_abc-1","conversation_new":true}""",
                        """{"event":"phone_action.request","request_id":"pa_1","kind":"directions","action":{"destination":"Huntsville Hospital","mode":"driving"}}""",
                        """{"event":"phone_action.request","request_id":"pa_2","kind":"call","action":{"number":"+1 256 555 0100","name":"Sarah Chen"}}""",
                        """{"event":"approval.request","request_id":"pa_2","execution_generation":1,"command":"Call Sarah Chen (+1 256 555 0100)","description":"Call?"}""",
                        """{"event":"phone_action.request","request_id":"pa_3","kind":"text","action":{"number":"5550100","message":"hi"}}""",
                        """{"event":"run.completed","output":"Opened directions."}""",
                    ),
                    "text/event-stream",
                )
            },
            phoneActions = { listOf(PhoneActions.CALL, PhoneActions.DIRECTIONS) },
            openDirections = { opened = it; PhoneAnswer(true, "Directions are open in Maps.") },
        )
        val events = mutableListOf<AgentEvent>()
        agent.turn("take me to the hospital", false, TurnDelivery.Speak, emptySet(), null) { events.add(it); true }

        val body = Json.parseObject(seen.first { it.path == "/v1/runs" }.body)!!
        assertEquals(listOf("call", "directions"), body["phone_actions"])
        assertEquals("Huntsville Hospital", opened?.destination)
        val results = seen.filter { it.path.endsWith("/tool_result") }.map { Json.parseObject(it.body)!! }
        assertEquals(listOf("pa_1"), results.map { it["request_id"] })
        assertEquals(true, results[0]["ok"])

        // Confirmed actions go to the keyboard, which pairs them with their approval.
        val asked = events.filterIsInstance<AgentEvent.PhoneActionRequest>()
        assertEquals(listOf("pa_2", "pa_3"), asked.map { it.requestId })
        assertTrue(asked[0].allowed)
        assertEquals("Call Sarah Chen (+1 256 555 0100)?", asked[0].action!!.question())
        // Texts are off here: passed on as not allowed, so the keyboard says no.
        assertFalse(asked[1].allowed)
    }

    @Test
    fun `directions that are off are refused by the phone`() {
        val agent = start(
            events = { ex, _ ->
                ex.reply(
                    200,
                    sse(
                        """{"event":"run.started","run_id":"r_abc-1","conversation_new":true}""",
                        """{"event":"phone_action.request","request_id":"pa_1","kind":"directions","action":{"destination":"x"}}""",
                        """{"event":"run.completed","output":"ok"}""",
                    ),
                    "text/event-stream",
                )
            },
            openDirections = { error("must not open") },
        )
        agent.turn("go", false, TurnDelivery.Speak, emptySet(), null) { true }
        val result = Json.parseObject(seen.first { it.path.endsWith("/tool_result") }.body)!!
        assertEquals(false, result["ok"])
        assertEquals("Directions are off on this phone", result["output"])
        assertFalse(Json.parseObject(seen.first { it.path == "/v1/runs" }.body)!!.containsKey("phone_actions"))
    }

    @Test
    fun `a calendar request carries its range to the reader`() {
        var asked: PhoneQuery? = null
        val agent = start(
            events = { ex, _ ->
                ex.reply(
                    200,
                    sse(
                        """{"event":"run.started","run_id":"r_abc-1","conversation_new":true}""",
                        """{"event":"phone_context.request","request_id":"pc_1","kind":"calendar","query":{"date":"2026-12-22","days":30}}""",
                        """{"event":"phone_context.request","request_id":"pc_2","kind":"contacts","query":{"name":"Sarah"}}""",
                        """{"event":"run.completed","output":"You have the dentist at 9:30."}""",
                    ),
                    "text/event-stream",
                )
            },
            phoneSignals = { listOf(PhoneContext.CALENDAR, PhoneContext.CONTACTS) },
            readPhone = { kind, query ->
                if (kind == PhoneContext.CALENDAR) asked = query
                PhoneAnswer(true, if (kind == PhoneContext.CALENDAR) "{\"events\":[]}" else "{\"contacts\":[]}")
            },
        )
        val events = mutableListOf<AgentEvent>()
        agent.turn("what's on tomorrow", false, TurnDelivery.Speak, emptySet(), null) { events.add(it); true }
        assertEquals(PhoneQuery("2026-12-22", 7, null), asked)
        assertEquals(2, seen.count { it.path.endsWith("/tool_result") })
        assertEquals(setOf("calendar", "contacts"), events.filterIsInstance<AgentEvent.PhoneUsed>().last().kinds)
        assertEquals("Used your calendar and contacts", PhoneContext.usedLine(setOf("contacts", "calendar")))
    }

    @Test
    fun `a calendar range starts at local midnight and is at most a week`() {
        val zone = java.time.ZoneId.of("America/Chicago")
        val today = java.time.LocalDate.of(2026, 12, 21)
        val (start, end) = PhoneQuery("2026-12-22", 2).range(zone, today)
        assertEquals(java.time.ZonedDateTime.of(2026, 12, 22, 0, 0, 0, 0, zone).toInstant().toEpochMilli(), start)
        assertEquals(2 * 24 * 3600_000L, end - start)
        val (s2, e2) = PhoneQuery("Friday", 99).range(zone, today)
        assertEquals(java.time.ZonedDateTime.of(2026, 12, 21, 0, 0, 0, 0, zone).toInstant().toEpochMilli(), s2)
        assertEquals(7 * 24 * 3600_000L, e2 - s2)
        assertEquals(PhoneQuery(), PhoneQuery.of(null))
        assertEquals("Sarah", PhoneQuery(name = "  Sarah ").lookupName())
        assertNull(PhoneQuery(name = " ").lookupName())
    }

    @Test
    fun `calendar answers are local times with no attendees and fit the size limit`() {
        val zone = java.time.ZoneId.of("America/Chicago")
        fun at(h: Int, m: Int = 0) = java.time.ZonedDateTime.of(2026, 12, 22, h, m, 0, 0, zone).toInstant().toEpochMilli()
        val dayUtc = java.time.LocalDate.of(2026, 12, 25).atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli()
        val json = PhoneCalendar.answerJson(
            listOf(
                PhoneEvent("Holiday", dayUtc, dayUtc + 24 * 3600_000L, true, null),
                PhoneEvent(" Dentist ", at(9, 30), at(10, 15), false, "Main St"),
            ),
            zone,
        )
        assertEquals(
            """{"events":[{"title":"Dentist","start":"2026-12-22T09:30","end":"2026-12-22T10:15","location":"Main St"},""" +
                """{"title":"Holiday","start":"2026-12-25","end":"2026-12-25","all_day":true}]}""",
            json,
        )
        val many = (0 until 40).map { PhoneEvent("x".repeat(200), at(8), at(9), false, "y".repeat(200)) }
        val big = PhoneCalendar.answerJson(many, zone)
        assertTrue("${big.length}", big.toByteArray().size <= PhoneContext.MAX_ANSWER_BYTES)
        val parsed = Json.parseObject(big)!!
        assertEquals(true, parsed["more"])
        assertTrue((parsed["events"] as List<*>).size < PhoneCalendar.MAX_EVENTS)
    }

    @Test
    fun `contacts answers hold at most five matches with labelled values`() {
        val json = PhoneContacts.answerJson(
            listOf(
                PhoneContact(
                    "Sarah Lee",
                    phones = listOf(Labelled("Mobile", "+1 256 555 0100"), Labelled(null, "+1 256 555 0100"), Labelled("Work", " ")),
                    emails = listOf(Labelled(null, "sarah@example.com")),
                ),
                PhoneContact(" "),
            ) + (1..10).map { PhoneContact("Sarah $it") },
        )
        val contacts = Json.parseObject(json)!!["contacts"] as List<*>
        assertEquals(PhoneContacts.MAX_CONTACTS, contacts.size)
        assertEquals(
            mapOf(
                "name" to "Sarah Lee",
                "phones" to listOf(mapOf("label" to "Mobile", "value" to "+1 256 555 0100")),
                "emails" to listOf(mapOf("value" to "sarah@example.com")),
            ),
            contacts[0],
        )
        assertEquals("Sarah 1", (contacts[1] as Map<*, *>)["name"])
    }

    @Test
    fun `phone signals are offered only when switched on and known to the service`() {
        assertEquals(listOf("location"), PhoneContext.offered(setOf("location", "calendar"), setOf("location")))
        assertEquals(emptyList<String>(), PhoneContext.offered(setOf("location"), emptySet()))
        assertEquals(emptyList<String>(), PhoneContext.offered(emptySet(), setOf("location")))
        val none = Json.parseObject(RunsApi.runBody("hi", "s", "i", emptyList()))!!
        assertFalse(none.containsKey("phone_context"))
        val caps = HostedCapabilities.parse(CAPS_DEV.replace("\"local_actions\":true,", "\"local_actions\":true,\"phone_context\":[\"location\"],"))!!
        assertEquals(setOf("location"), caps.phoneContext)
        assertEquals(emptySet<String>(), HostedCapabilities.parse(CAPS_DEV)!!.phoneContext)
    }

    @Test
    fun `a location leaves the phone rounded, and a failed read is an answer`() {
        assertEquals("""{"lat":-0.01,"lon":0.00}""", PhoneLocation(-0.006, 0.004).answerJson())
        // A comma-decimal language still writes dots.
        val before = java.util.Locale.getDefault()
        try {
            java.util.Locale.setDefault(java.util.Locale.GERMANY)
            assertEquals("""{"lat":48.14,"lon":11.58,"city":"Munich"}""", PhoneLocation(48.137, 11.576, "Munich", " ", "DEU").answerJson())
        } finally {
            java.util.Locale.setDefault(before)
        }
        assertNull(PhoneLocation.of(91.0, 0.0, null, null, null))
        assertEquals(PhoneAnswer(false, "could not read it on this phone"), PhoneContext.answer("location", PhoneQuery(), listOf("location")) { _, _ -> error("no fix") })
        assertEquals("Used your location", PhoneContext.usedLine(setOf("location")))
        assertEquals("", PhoneContext.usedLine(emptySet()))
        assertEquals("en-US", PhoneContext.localeTag(java.util.Locale.US))
        assertNull(PhoneContext.localeTag(java.util.Locale.ROOT))
        assertEquals("en-US", Json.parseObject(RunsApi.runBody("hi", "s", "i", emptyList(), locale = "en-US"))!!["locale"])
    }

    @Test
    fun `the app and field type go with the instructions, never for a password`() {
        val gmail = FieldInfo.of("com.google.android.gm", "Gmail", 0x1 or 0x50 or 0x20000, 0x4)!!
        assertEquals(
            "The user is typing in Gmail (com.google.android.gm), in a long message, such as an email body; " +
                "its action key is Send. When a reply is meant for the field, fit it to that.",
            gmail.line(),
        )
        assertEquals("a search box", FieldInfo.of("com.android.chrome", null, 0x1, 0x3)!!.kind)
        assertEquals("a chat message", FieldInfo.of("org.thoughtcrime.securesms", "Signal", 0x1 or 0x40, 0x4)!!.kind)
        assertEquals("a phone number field", FieldInfo.of("com.android.dialer", "Phone", 0x3, 0)!!.kind)
        assertNull(FieldInfo.of("com.bank.app", "Bank", 0x1 or 0x80, 0x6))
        assertNull(FieldInfo.of("com.bank.app", "Bank", 0x2 or 0x10, 0x6))
        assertNull(FieldInfo.of("bad pkg\n", null, 0x1, 0))
        assertTrue(FieldInfo.of("com.example", "com.example", 0x1, 0)!!.line().startsWith("The user is typing in com.example, in a one-line"))

        val agent = start(field = gmail)
        agent.turn("make this nicer", false, TurnDelivery.Speak, emptySet(), null) { true }
        val body = Json.parseObject(seen.first { it.path == "/v1/runs" }.body)!!
        assertTrue((body["instructions"] as String).endsWith(gmail.line()))
    }

    @Test
    fun `the phone's state leaves as known parts only`() {
        assertEquals("""{"battery":42,"charging":true,"network":"wifi","dnd":false}""", PhoneDevice(42, true, "wifi", false).answerJson())
        assertEquals("""{"battery":7}""", PhoneDevice(7, null, "bluetooth", null).answerJson())
        assertEquals("{}", PhoneDevice(140).answerJson())
        assertEquals("Used your location and phone's status", PhoneContext.usedLine(setOf("device", "location")))
        assertEquals(listOf("location", "device"), PhoneContext.offered(setOf("device", "location"), setOf("location", "device")))
    }

    @Test
    fun `local targets are sent only to a service that takes local actions`() {
        val body = Json.parseObject(RunsApi.runBody("hi", "s", "i", emptyList()))!!
        assertFalse(body.containsKey("local_targets"))
    }

    @Test
    fun `a hosted address is https with a v1 path unless it says otherwise`() {
        assertEquals("https://agent.example.com/v1", Endpoint.normalizeHosted(" agent.example.com/ "))
        assertEquals("http://10.0.0.5:8080/v1", Endpoint.normalizeHosted("http://10.0.0.5:8080"))
        assertEquals("https://agent.example.com/api/v1", Endpoint.normalizeHosted("https://agent.example.com/api/v1"))
        assertEquals("", Endpoint.normalizeHosted("  "))
        assertEquals("https://agent.example.com/v1/runs", Endpoint.apiUrl(Endpoint.normalizeHosted("agent.example.com"), "runs"))
    }

    // ── What the agent is told: the desktop app's words ──────────────────────

    @Test
    fun `a spoken turn from the keyboard says it can type and rewrite`() {
        val (input, instructions) = HostedPrompt.compose("write Sam a reply", TurnDelivery.Speak, setOf("type", "rewrite"), null)
        assertEquals("write Sam a reply", input)
        assertTrue(instructions.startsWith(HostedPrompt.DEFAULT_INSTRUCTIONS + "\n\n"))
        assertTrue(instructions.contains("start your reply with [[type]]"))
        assertTrue(instructions.contains("reply with exactly [[rewrite]]"))
        val typeOnly = HostedPrompt.compose("hi", TurnDelivery.Speak, setOf("type"), null).second
        assertFalse(typeOnly.contains("[[rewrite]]"))
        assertEquals(HostedPrompt.DEFAULT_INSTRUCTIONS, HostedPrompt.compose("hi", TurnDelivery.Speak, emptySet(), null).second)
    }

    @Test
    fun `the field's text is shown with the cursor`() {
        val (input, _) = HostedPrompt.compose("finish this", TurnDelivery.Speak, setOf("type"), FieldContext("Dear Sam, 👋 thanks", 11))
        assertTrue(input.startsWith("finish this\n\nTEXT ALREADY IN THE FIELD"))
        assertTrue(input.contains("<<<\nDear Sam, 👋[CURSOR] thanks\n>>>"))
        val atEnd = HostedPrompt.compose("go on", TurnDelivery.Type, emptySet(), FieldContext("Hi", 99))
        assertTrue(atEnd.first.contains("<<<\nHi[CURSOR]\n>>>"))
        assertEquals(HostedPrompt.DEFAULT_INSTRUCTIONS + "\n\n" + HostedPrompt.TYPE_INSTRUCTIONS, atEnd.second)
        assertEquals("hi", HostedPrompt.compose("hi", TurnDelivery.Speak, setOf("type"), FieldContext("  ", 0)).first)
        val selected = HostedPrompt.compose("what is this", TurnDelivery.Speak, setOf("type"), FieldContext("Hi café", 7, "café")).first
        assertTrue(selected, selected.contains("<<<\nHi café[CURSOR]\n>>>\n\nTEXT THE USER HAS SELECTED"))
        assertTrue(selected, selected.endsWith("<<<\ncafé\n>>>"))
        val alone = HostedPrompt.compose("what is this", TurnDelivery.Speak, setOf("type"), FieldContext("", 0, "café")).first
        assertTrue(alone, alone.startsWith("what is this\n\nTEXT THE USER HAS SELECTED"))
    }

    @Test
    fun `a rewrite carries the text to change and its field`() {
        val (input, instructions) = HostedPrompt.compose(
            "make it formal",
            TurnDelivery.Rewrite("hey sam", "Note: hey sam"),
            emptySet(),
            FieldContext("ignored", 0),
        )
        assertEquals(
            "make it formal\n\nTEXT TO CHANGE:\n<<<\nhey sam\n>>>\n\nIt is part of everything in the text field, " +
                "shown here for context only:\n<<<\nNote: hey sam\n>>>",
            input,
        )
        assertTrue(instructions.endsWith(HostedPrompt.REWRITE_INSTRUCTIONS))
        val whole = HostedPrompt.compose("fix it", TurnDelivery.Rewrite("teh", "teh"), emptySet(), null).first
        assertEquals("fix it\n\nTEXT TO CHANGE:\n<<<\nteh\n>>>", whole)
    }

    @Test
    fun `a skill that runs by itself gets its own conversation and no approvals`() {
        val agent = start(
            events = { ex, _ ->
                ex.reply(
                    200,
                    sse(
                        """{"event":"run.started","run_id":"r_abc-1","conversation_new":true}""",
                        """{"event":"approval.request","request_id":"p1","execution_generation":2,"command":"delete it","description":"Delete?"}""",
                        """{"event":"run.completed","output":"Two meetings today."}""",
                    ),
                    "text/event-stream",
                )
            },
        )
        val started = mutableListOf<String>()
        val run = agent.runScheduled("morning-briefing") { started += it }
        assertEquals(ScheduledRun(started.single(), true, "Two meetings today."), run)
        val body = Json.parseObject(seen.first { it.path == "/v1/runs" }.body)!!
        assertEquals("Scheduled: morning-briefing", body["input"])
        assertEquals(run.sessionId, body["session_id"])
        assertTrue("not the conversation the person is in", run.sessionId != "voxctrl-session1")
        assertTrue((body["instructions"] as String).endsWith(HostedPrompt.SCHEDULED_INSTRUCTIONS))
        val answer = Json.parseObject(seen.single { it.path.endsWith("/approval") }.body)!!
        assertEquals("deny", answer["choice"])
    }

    @Test
    fun `a skill the agent would not start says why and can be tried again`() {
        val refused = start(create = { it.reply(429, """{"error":{"message":"You have used this month's turns."}}""") })
        val run = refused.runScheduled("morning-briefing")
        assertFalse(run.started)
        assertNull(run.reply)
        assertTrue(run.error!!, run.error!!.contains("this month's turns"))
    }

    @Test
    fun `a past conversation is gone on with until it is deleted`() {
        var made = 0
        val sessions = HostedSessions(newId = { "new${++made}" })
        assertEquals("new1" to true, sessions.forTurn(false))
        sessions.resume("old")
        assertEquals("old" to false, sessions.forTurn(false))
        sessions.forget("another")
        assertEquals("old" to false, sessions.forTurn(false))
        sessions.forget("old")
        assertEquals("new2" to true, sessions.forTurn(false))
    }

    @Test
    fun `what the agent offers daily is read from its capabilities and skills`() {
        val caps = HostedCapabilities.parse(
            CAPS_DEV.replace("\"skills_api\"", "\"task_repeat\":true,\"conversation_messages\":true,\"skill_schedules\":true,\"words_api\":true,\"skills_api\""),
        )!!
        assertTrue(caps.taskRepeat && caps.conversationMessages && caps.skillSchedules && caps.words)
        assertFalse(HostedCapabilities.parse(CAPS_DEV)!!.let { it.taskRepeat || it.conversationMessages || it.skillSchedules || it.words })
        val list = AgentSkills.parseList(
            """{"skills":[{"id":"a","name":"brief","schedule":"0 8 * * 1-5"},{"id":"b","name":"x","schedule":null}],"scheduled_limit":10}""",
        )!!
        assertEquals(listOf("0 8 * * 1-5", null), list.skills.map { it.schedule })
        assertEquals(10, list.scheduledLimit)
    }

    private companion object {
        const val GALLERY = """{"skills":[
            {"slug":"email-reply","version":1,"name":"email-reply","description":"Use when…","schedule":null,"skill_md":"---"},
            {"slug":"../x","version":1,"name":"bad","description":""},
            {"slug":"meeting-prep","version":1,"name":"meeting-prep","description":"","schedule":null,"skill_md":"---"}]}"""

        const val CAPS_DEV = """{"object":"voxctrl.agent.capabilities","platform":"voxagent","model":"gemma-4-26b-a4b",
            "auth":{"type":"bearer","required":true},"privacy_mode":"dev",
            "features":{"run_submission":true,"run_events_sse":true,"run_status":true,"run_stop":true,
            "run_approval":true,"tool_progress_events":true,"approval_events":true,"local_actions":true,
            "skills_api":true,"sealed_transport":false}}"""

        val STANDARD = arrayOf(
            """{"event":"run.started","run_id":"r_abc-1","conversation_new":false,"dev_mode":true}""",
            """{"event":"tool.started","tool":"web_search","preview":"weather   Huntsville tomorrow"}""",
            """{"event":"tool.completed","tool":"web_search","ok":true}""",
            """{"event":"message.delta","delta":"Tomorrow looks sunny, "}""",
            """{"event":"message.delta","delta":"with a high of 61."}""",
            """{"event":"run.completed","output":"Tomorrow looks sunny, with a high of 61.","usage":{"input_tokens":3980,"output_tokens":14}}""",
        )
    }
}
