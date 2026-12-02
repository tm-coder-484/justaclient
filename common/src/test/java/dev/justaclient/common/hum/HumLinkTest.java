package dev.justaclient.common.hum;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;

class HumLinkTest {
	private static void await(String what, BooleanSupplier done) {
		long deadline = System.currentTimeMillis() + 5000;
		while (!done.getAsBoolean()) {
			assertTrue(System.currentTimeMillis() < deadline, "waited too long for " + what);
			try {
				Thread.sleep(2);
			} catch (InterruptedException e) {
				throw new AssertionError(e);
			}
		}
	}

	@Test
	void anAnswerIsReadFieldByField() {
		HumReply reply = HumReply.parse("ok\tstatus=playing\ttitle=Tab\\there \\\\ and\\nthere\tt=One\u001FA\tt=Two\u001F\tposition=1500\tbroken\tempty=");
		assertTrue(reply.ok());
		assertEquals("Tab\there \\ and\nthere", reply.get("title"));
		assertEquals(List.of("One\u001FA", "Two\u001F"), reply.all("t"));
		assertEquals(1500, reply.number("position"));
		assertEquals(0, reply.number("title"));
		assertEquals("", reply.get("missing"));
		assertTrue(reply.has("empty"));
		assertFalse(reply.has("broken"));
		assertFalse(HumReply.parse("error\tmessage=unknown request: dance").ok());
		assertFalse(HumReply.parse("").ok());
		String awkward = "a\tb\\c\r\nd=e";
		assertEquals(awkward, HumReply.unescape(HumReply.escape(awkward)));
	}

	@Test
	void theStateSaysWhatIsPlayingAndWhere() {
		HumState state = HumState.from(HumReply.parse("ok\tprotocol=1\tstatus=playing\tposition=1000\tduration=4000\tvolume=35\tshuffle=on\trepeat=one"
			+ "\tscope=playlist\tplaylist=Rock/Live\tindex=2\tcount=9\tlibrary=3\ttitle=Loud\tartist=Band\talbum=Live\tcover=1f\tpath=C:\\\\m\\\\a.mp3"), 0L);
		assertEquals(HumState.Status.PLAYING, state.status());
		assertEquals("Loud", state.title());
		assertEquals(35, state.volume());
		assertTrue(state.shuffle());
		assertEquals("one", state.repeat());
		assertTrue(state.playing("Rock/Live"));
		assertFalse(state.playing(""));
		assertFalse(state.playing("Rock"));
		assertEquals(2, state.index());
		assertTrue(state.hasCover());
		// Half a second on, the position has moved half a second; it never runs past the end.
		assertEquals(1500, state.positionAt(500_000_000L));
		assertEquals(4000, state.positionAt(60_000_000_000L));
		HumState stopped = HumState.from(HumReply.parse("ok\tstatus=stopped\tscope=all\tcount=5"), 0L);
		assertFalse(stopped.hasTrack());
		assertFalse(stopped.hasCover());
		assertTrue(stopped.playing(""));
		assertEquals(0, stopped.positionAt(1_000_000_000L));
	}

	@Test
	void theLinkFollowsHumAndCarriesOutWhatIsAsked() {
		HumDemo hum = new HumDemo();
		HumLink link = new HumLink(() -> hum);
		AtomicInteger changes = new AtomicInteger();
		link.onChange(changes::incrementAndGet);
		assertNull(link.state(), "nothing is opened until someone wants the link");
		link.retain();
		try {
			await("the first state", link::connected);
			HumState state = link.state();
			assertEquals("Harbour Lights", state.title());
			assertTrue(state.playing("Chill"));
			await("the picture", () -> link.cover() != null);
			assertEquals(state.cover(), link.cover().id());
			// PNG files start with these bytes.
			assertEquals((byte) 0x89, link.cover().image()[0]);
			assertEquals('P', link.cover().image()[1]);

			int before = changes.get();
			link.next();
			await("the next song", () -> link.state().title().equals("Window Seat"));
			assertTrue(changes.get() > before, "a change is announced");
			link.pick("Road Trip", 2);
			await("the picked song", () -> link.state().title().equals("Sunroof"));
			assertTrue(link.state().playing("Road Trip"));
			assertEquals(2, link.state().index());
			link.play("");
			await("all the songs", () -> link.state().playing(""));
			assertEquals("Night Drive", link.state().title());
			link.toggle();
			await("the pause", () -> link.state().status() == HumState.Status.PAUSED);
			link.toggleShuffle();
			link.cycleRepeat();
			link.volume(35);
			link.seek(90_000);
			await("the settings", () -> link.state().shuffle() && link.state().repeat().equals("one") && link.state().volume() == 35
				&& link.state().positionMs() == 90_000);

			// The playlists and a list's songs are fetched only once a screen asks for them.
			assertTrue(link.playlists().isEmpty());
			assertFalse(hum.heard.contains("playlists"));
			link.wantPlaylists(true);
			await("the playlists", () -> !link.playlists().isEmpty());
			assertEquals(List.of("Chill", "Gaming", "Gaming/Boss fights", "Road Trip", "Evening"), link.playlists().stream().map(HumLink.Playlist::name).toList());
			HumLink.Playlist inner = link.playlists().get(2);
			assertEquals("Boss fights", inner.shortName());
			assertEquals(1, inner.depth());
			assertFalse(inner.top());
			assertEquals(5, link.playlists().get(1).count(), "a folder holds the songs of the folders inside it");
			assertEquals(14, link.allCount());
			link.view("Gaming/Boss fights");
			await("the songs", () -> link.tracks() != null && link.tracks().name().equals("Gaming/Boss fights"));
			assertEquals(List.of(new HumLink.Track("Final Form", "Checkpoint"), new HumLink.Track("No Continues", "Pixel Parade")), link.tracks().tracks());
			link.view("");
			await("all the songs", () -> link.tracks().name().isEmpty() && link.tracks().tracks().size() == 14);
			link.viewQueue();
			await("the queue", () -> link.tracks().queue());
			assertEquals(14, link.tracks().tracks().size());
			// Once fetched they are not asked for again, until Hum reads its folders again.
			long asked = hum.heard.stream().filter(r -> r.equals("playlists")).count();
			link.rescan();
			await("the reread", () -> hum.heard.stream().filter(r -> r.equals("playlists")).count() == asked + 1);
			assertEquals(1, hum.heard.stream().filter(r -> r.equals("tracks Gaming/Boss fights")).count());
		} finally {
			link.release();
		}
	}

	@Test
	void draggingASliderSendsOnlyWhereItEndedUp() {
		AtomicBoolean open = new AtomicBoolean();
		HumDemo hum = new HumDemo();
		HumLink link = new HumLink(() -> {
			if (!open.get()) {
				throw new IOException("not yet");
			}
			return hum;
		});
		// Queued while nothing reads the queue: each replaces the one before.
		for (int v = 0; v <= 100; v++) {
			link.volume(v);
			link.seek(v * 1000L);
		}
		open.set(true);
		link.retain();
		try {
			await("the volume", () -> link.connected() && link.state().volume() == 100 && link.state().positionMs() >= 100_000);
			assertEquals(1, hum.heard.stream().filter(r -> r.startsWith("volume ")).count());
			assertEquals(1, hum.heard.stream().filter(r -> r.startsWith("seek ")).count());
		} finally {
			link.release();
		}
	}

	@Test
	void whenHumIsNotRunningTheLinkWaitsAndThenFindsIt() {
		AtomicBoolean running = new AtomicBoolean();
		AtomicInteger tries = new AtomicInteger();
		HumDemo hum = new HumDemo();
		HumLink link = new HumLink(() -> {
			tries.incrementAndGet();
			if (!running.get()) {
				throw new IOException("no pipe");
			}
			return new HumLink.Transport() {
				@Override
				public String ask(String request) throws IOException {
					if (!running.get()) {
						throw new IOException("Hum closed the pipe");
					}
					return hum.ask(request);
				}

				@Override
				public void close() {
				}
			};
		});
		link.retain();
		try {
			await("the first try", () -> tries.get() == 1);
			assertFalse(link.connected());
			// Hum starts. A button pressed now looks for it at once instead of waiting out the pause between tries.
			running.set(true);
			link.toggle();
			await("the connection", link::connected);
			assertEquals(2, tries.get());
			assertNotNull(link.state());
			// Hum quits: the state goes, and with it the picture.
			running.set(false);
			link.next();
			await("the loss", () -> !link.connected());
			assertNull(link.cover());
		} finally {
			link.release();
		}
	}
}
