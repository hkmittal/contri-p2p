package app.contri.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class EngineTest {
    private fun node(id: String, name: String, seed: Int, autoAccept: Boolean = false) =
        ContriNode(id, name, Crypto.identityFromSeed(ByteArray(32) { seed.toByte() }), { 337 }, autoAccept)

    private fun deliver(msgs: List<ContriNode.Outgoing>, from: ContriNode, nodes: Map<String, ContriNode>) {
        for (m in msgs) {
            assertTrue("not a single GSM-7 SMS: ${m.text}", Gsm7.isSafeSms(m.text))
            nodes.getValue(m.to).receive(from.id, m.text)
        }
    }

    private fun inr(n: ContriNode, peer: String) = n.peer(peer).ledger.state().balances["INR"] ?: 0L

    @Test
    fun tamperedAndForeignMessagesAreIgnored() {
        val a = node("+911", "A", 1)
        val b = node("+912", "B", 2)
        a.addEntry(b.id, ContriNode.NewEntry(Kind.THEY_OWE, 6000, "ice cream"))
        val sms = a.flush().single().text
        val start = sms.indexOf("#C1") + 3
        val flipped = sms.substring(0, start + 2) + (if (sms[start + 2] == 'A') 'B' else 'A') + sms.substring(start + 3)
        assertFalse(b.receive(a.id, flipped))
        assertFalse(b.receive(a.id, "Your OTP is 123456"))
        assertFalse(b.receive(a.id, "#C9AAAAAA"))
        assertTrue(b.receive(a.id, sms))
        assertEquals(-6000L, b.peer(a.id).ledger.state().pending["INR"])
    }

    @Test
    fun lossyDuplicatingReorderingNetworkConverges() {
        for (seed in listOf(11, 22, 33, 44, 55)) {
            val rand = Random(seed)
            val people = listOf("+9101", "+9102", "+9103", "+9104").mapIndexed { i, id -> node(id, "P$i", 20 + i, true) }
            val nodes = people.associateBy { it.id }
            var inFlight = ArrayList<Pair<ContriNode, ContriNode.Outgoing>>()
            var created = 0
            repeat(60) { round ->
                if (round < 30) {
                    repeat(2) {
                        val a = people[rand.nextInt(4)]
                        val b = people.filter { it !== a }[rand.nextInt(3)]
                        a.addEntry(
                            b.id,
                            ContriNode.NewEntry(rand.nextInt(4), rand.nextLong(1, 500_000), listOf("dinner", "cab", "rent", "snacks at goa", "")[rand.nextInt(5)]),
                        )
                        created++
                    }
                }
                for (p in people) {
                    for (msg in p.flush(forceSync = round % 5 == 4)) {
                        if (rand.nextDouble() < 0.3) continue // lost
                        inFlight.add(p to msg)
                        if (rand.nextDouble() < 0.1) inFlight.add(p to msg) // duplicated
                    }
                }
                inFlight.shuffle(rand) // reordered
                val (now, later) = inFlight.partition { rand.nextDouble() < 0.7 }
                inFlight = ArrayList(later)
                for ((from, msg) in now) deliver(listOf(msg), from, nodes)
            }
            repeat(12) {
                for ((from, msg) in inFlight) deliver(listOf(msg), from, nodes)
                inFlight.clear()
                for (p in people) deliver(p.flush(forceSync = true), p, nodes)
            }
            var total = 0
            for (a in people) for (b in people) {
                if (a === b || !a.peers.containsKey(b.id)) continue
                val la = a.peer(b.id).ledger
                val lb = b.peer(a.id).ledger
                assertEquals("seed $seed ${a.id}-${b.id}", la.hash(), lb.hash())
                assertEquals(inr(a, b.id), -inr(b, a.id))
                for (p in la.mine.values) assertEquals("seed $seed", Status.ACCEPTED, p.status)
                total += la.sentCount()
            }
            assertEquals(created, total)
        }
    }

    @Test
    fun budgetKeepsQueuesForLater() {
        val a = node("+910", "A", 7)
        for (i in 1..5) a.addEntry("+91$i", ContriNode.NewEntry(Kind.THEY_OWE, 100, "tea"))
        val first = a.flush(budget = 3)
        assertEquals(3, first.size)
        val rest = a.flush(budget = 100)
        assertEquals(2, rest.size)
        assertEquals(5, (first + rest).map { it.to }.toSet().size)
    }

    @Test
    fun manyEntriesShareOneSms() {
        val a = node("+911", "A", 5)
        val b = node("+912", "B", 6, autoAccept = true)
        val nodes = mapOf(a.id to a, b.id to b)
        a.addEntry(b.id, ContriNode.NewEntry(Kind.THEY_OWE, 100, "x"))
        deliver(a.flush(), a, nodes)
        deliver(b.flush(), b, nodes)
        listOf("dinner", "cab", "movie tickets", "snacks", "petrol", "coffee", "beer", "toll", "parking", "lunch")
            .forEachIndexed { i, d -> a.addEntry(b.id, ContriNode.NewEntry(Kind.THEY_OWE, (i + 1) * 10_000L, d)) }
        val msgs = a.flush()
        assertTrue("10 entries took ${msgs.size} SMS", msgs.size <= 2)
        deliver(msgs, a, nodes)
        assertEquals(1, b.flush().also { deliver(it, b, nodes) }.size)
        assertEquals(100L + 55 * 10_000L, inr(a, b.id))
    }
}
