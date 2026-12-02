package dev.justaclient.common.hum;

import java.awt.Color;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.imageio.ImageIO;

/**
 * A pretend Hum that answers as the real one does, with a small made-up music folder. It lets the Hum screen be looked
 * at and clicked through on any computer ({@code -Djustaclient.humDemo=true}), and the tests talk to it.
 */
public final class HumDemo implements HumLink.Transport {
	private static final char UNIT = HumReply.UNIT;

	private final Map<String, List<String[]>> lists = new LinkedHashMap<>();
	private final List<String[]> all = new ArrayList<>();
	/** The list being played through: empty for all the songs. */
	private String playlist = "";
	private int index;
	private boolean playing = true;
	private boolean stopped;
	private long positionMs = 42_000;
	private long sampledAt = System.currentTimeMillis();
	private int volume = 60;
	private boolean shuffle;
	private String repeat = "all";
	private long library = 1;
	/** Every request received, oldest first, for the tests. */
	public final List<String> heard = new ArrayList<>();

	public HumDemo() {
		add("", "Night Drive", "Low Tide", 214);
		add("", "Paper Planes", "Field Notes", 187);
		add("Chill", "Slow Morning", "Low Tide", 243);
		add("Chill", "Harbour Lights", "Low Tide", 201);
		add("Chill", "Window Seat", "Mira Vale", 176);
		add("Chill", "Tea for Two Thousand", "", 232);
		add("Gaming", "Boss Rush", "Pixel Parade", 152);
		add("Gaming", "Second Wind", "Pixel Parade", 198);
		add("Gaming", "Speedrun Any Percent", "Checkpoint", 121);
		add("Gaming/Boss fights", "Final Form", "Checkpoint", 263);
		add("Gaming/Boss fights", "No Continues", "Pixel Parade", 207);
		add("Road Trip", "Open Road", "The Long Way", 229);
		add("Road Trip", "Are We There Yet", "The Long Way", 174);
		add("Road Trip", "Sunroof", "Mira Vale", 196);
		List<String[]> evening = new ArrayList<>(lists.get("Chill").subList(0, 2));
		evening.add(lists.get("Road Trip").get(2));
		lists.put("Evening", evening);
		playlist = "Chill";
		index = 1;
	}

	private void add(String list, String title, String artist, int seconds) {
		String[] song = {title, artist, list.isEmpty() ? "" : list.substring(list.lastIndexOf('/') + 1), Integer.toString(seconds * 1000)};
		all.add(song);
		// A folder holds everything in the folders inside it, as Hum's do.
		for (String name = list; !name.isEmpty(); name = name.contains("/") ? name.substring(0, name.lastIndexOf('/')) : "") {
			lists.computeIfAbsent(name, n -> new ArrayList<>()).add(song);
		}
	}

	private List<String[]> queue() {
		return playlist.isEmpty() ? all : lists.get(playlist);
	}

	private String[] song() {
		return queue().get(index);
	}

	private long duration() {
		return Long.parseLong(song()[3]);
	}

	private long position() {
		long now = System.currentTimeMillis();
		if (playing && !stopped) {
			positionMs += now - sampledAt;
		}
		sampledAt = now;
		while (positionMs >= duration()) {
			positionMs -= duration();
			index = (index + 1) % queue().size();
		}
		return positionMs;
	}

	private void go(int to) {
		index = Math.floorMod(to, queue().size());
		positionMs = 0;
		sampledAt = System.currentTimeMillis();
		playing = true;
		stopped = false;
	}

	private String find(String name) {
		for (String known : lists.keySet()) {
			if (known.equalsIgnoreCase(name)) {
				return known;
			}
		}
		return null;
	}

	@Override
	public synchronized String ask(String request) {
		heard.add(request);
		String line = request.strip();
		int space = line.indexOf(' ');
		String word = space < 0 ? line : line.substring(0, space);
		String rest = space < 0 ? "" : line.substring(space + 1).strip();
		position();
		try {
			switch (word) {
				case "state", "" -> {
				}
				case "playlists" -> {
					StringBuilder out = new StringBuilder("ok\tlibrary=" + library + "\tall=" + all.size());
					lists.forEach((name, songs) -> out.append("\tlist=").append(name).append(UNIT).append(songs.size()).append(UNIT)
						.append(name.contains("/") ? 0 : 1));
					return out.toString();
				}
				case "tracks", "queue" -> {
					String name = word.equals("queue") ? playlist : rest.isEmpty() ? "" : find(rest);
					if (name == null) {
						return "error\tmessage=there is no playlist called " + rest;
					}
					List<String[]> songs = name.isEmpty() ? all : lists.get(name);
					StringBuilder out = new StringBuilder("ok\tlibrary=" + library + "\tname=" + name + "\tcount=" + songs.size());
					for (String[] song : songs) {
						out.append("\tt=").append(HumReply.escape(song[0])).append(UNIT).append(HumReply.escape(song[1]));
					}
					return out.toString();
				}
				case "cover" -> {
					return "ok\tid=" + coverId() + "\tdata=" + Base64.getEncoder().encodeToString(picture(coverId()));
				}
				case "play" -> {
					playing = true;
					stopped = false;
				}
				case "pause" -> playing = false;
				case "toggle" -> {
					playing = stopped || !playing;
					stopped = false;
				}
				case "stop" -> {
					stopped = true;
					playing = false;
					positionMs = 0;
				}
				case "next" -> go(index + 1);
				case "prev", "previous" -> go(positionMs > 3000 ? index : index - 1);
				case "seek" -> {
					long value = Long.parseLong(rest.replace("+", ""));
					positionMs = Math.max(0, Math.min(duration() - 1, rest.startsWith("+") || rest.startsWith("-") ? positionMs + value : value));
				}
				case "volume" -> {
					int value = Integer.parseInt(rest.replace("+", ""));
					volume = Math.max(0, Math.min(100, rest.startsWith("+") || rest.startsWith("-") ? volume + value : value));
				}
				case "shuffle" -> shuffle = rest.equals("on") || !rest.equals("off") && !shuffle;
				case "repeat" -> repeat = switch (rest) {
					case "", "cycle" -> repeat.equals("off") ? "all" : repeat.equals("all") ? "one" : "off";
					case "off", "all", "one" -> rest;
					default -> throw new IllegalArgumentException(rest);
				};
				case "playlist", "pick" -> {
					int cut = word.equals("pick") ? rest.indexOf(' ') : -1;
					String wanted = word.equals("pick") ? cut < 0 ? "" : rest.substring(cut + 1).strip() : rest;
					String name = wanted.isEmpty() ? "" : find(wanted);
					if (name != null) {
						playlist = name;
						go(word.equals("pick") ? Integer.parseInt(cut < 0 ? rest : rest.substring(0, cut)) : 0);
					}
				}
				case "jump" -> go(Integer.parseInt(rest));
				case "rescan" -> library++;
				default -> {
					return "error\tmessage=unknown request: " + word;
				}
			}
		} catch (RuntimeException e) {
			return "error\tmessage=cannot read: " + HumReply.escape(line);
		}
		String[] song = song();
		String status = stopped ? "stopped" : playing ? "playing" : "paused";
		String state = "ok\tprotocol=1\tstatus=" + status + "\tposition=" + positionMs + "\tduration=" + (stopped ? 0 : duration()) + "\tvolume=" + volume
			+ "\tshuffle=" + (shuffle ? "on" : "off") + "\trepeat=" + repeat + "\tscope=" + (playlist.isEmpty() ? "all" : "playlist") + "\tplaylist="
			+ playlist + "\tindex=" + index + "\tcount=" + queue().size() + "\tlibrary=" + library;
		if (stopped) {
			return state;
		}
		return state + "\ttitle=" + HumReply.escape(song[0]) + "\tartist=" + HumReply.escape(song[1]) + "\talbum=" + HumReply.escape(song[2]) + "\tcover="
			+ coverId() + "\tpath=C:\\\\Music\\\\" + HumReply.escape(song[0]) + ".mp3";
	}

	/** One picture for each artist, so the cover changes as the songs do. */
	private String coverId() {
		return Integer.toHexString(1 + Math.floorMod(song()[1].hashCode(), 0xFFFF));
	}

	private static byte[] picture(String id) {
		int seed = Integer.parseInt(id, 16);
		BufferedImage image = new BufferedImage(96, 96, BufferedImage.TYPE_INT_RGB);
		Graphics2D g = image.createGraphics();
		Color from = Color.getHSBColor(seed % 360 / 360f, 0.55f, 0.9f);
		Color to = Color.getHSBColor((seed % 360 + 70) / 360f, 0.7f, 0.45f);
		g.setPaint(new GradientPaint(0, 0, from, 96, 96, to));
		g.fillRect(0, 0, 96, 96);
		g.setColor(new Color(255, 255, 255, 60));
		g.fillOval(22, 22, 52, 52);
		g.dispose();
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		try {
			ImageIO.write(image, "png", out);
		} catch (IOException e) {
			return new byte[0];
		}
		return out.toByteArray();
	}

	@Override
	public void close() {
	}
}
