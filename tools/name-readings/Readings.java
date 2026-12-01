import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.regex.*;
import java.util.stream.*;
import java.util.zip.GZIPInputStream;

import com.ibm.icu.text.Transliterator;
import net.sourceforge.pinyin4j.PinyinHelper;

/**
 * The prototype of NameReadings, kept to build its dictionaries (see Build and the README): it loads the raw
 * dictionaries the resources are made from. NameReadings is the reference for the readings themselves.
 */
public class Readings {

	static final Transliterator ANY = Transliterator.getInstance("Any-Latin; Latin-ASCII");
	static final Transliterator KANA = Transliterator.getInstance("Katakana-Hiragana; Hiragana-Latin; Latin-ASCII");
	static final Transliterator HANGUL = Transliterator.getInstance("Hangul-Latin; Latin-ASCII");
	static final Transliterator T2S = Transliterator.getInstance("Traditional-Simplified");
	static final Transliterator S2T = Transliterator.getInstance("Simplified-Traditional");

	// Chinese: surname (simplified or traditional) -> Latin spellings
	final Map<String, Set<String>> zhSurname = new HashMap<>();
	// Japanese: kanji -> romaji, by kind
	final Map<String, Set<String>> jaSurname = new HashMap<>();
	final Map<String, Set<String>> jaGiven = new HashMap<>();
	// Arabic word -> Latin words, from JRC-Names
	final Map<String, Map<String, Integer>> arWord = new HashMap<>();
	// Korean surname syllable(s) -> spellings
	final Map<String, Set<String>> koSurname = new HashMap<>();

	Readings(Path dict) throws IOException {
		loadCedict(dict.resolve("cedict_1_0_ts_utf-8_mdbg.txt"));
		loadDialectSurnames(Paths.get("zh_surnames.tsv"));
		loadJmnedict(dict.resolve("JMnedict.xml"));
		if (Files.exists(dict.resolve("jrc-entities.gz")))
			loadJrc(dict.resolve("jrc-entities.gz"));
		loadKorean(Paths.get("ko_surnames.tsv"));
		for (String l : Files.readAllLines(dict.resolve("Unihan_Readings.txt"), StandardCharsets.UTF_8)) {
			final String[] f = l.split("\t");
			if (f.length == 3 && f[1].equals("kCantonese")) {
				final int cp = Integer.parseInt(f[0].substring(2), 16);
				if (cp <= 0xFFFF)
					jyutping.put((char) cp, f[2].split(" ")[0]);
			}
		}
	}

	// ---------- dictionaries

	static final Pattern CEDICT = Pattern.compile("^(\\S+) (\\S+) \\[([^\\]]+)\\] /(.*)/$");

	void loadCedict(Path p) throws IOException {
		for (String l : Files.readAllLines(p, StandardCharsets.UTF_8)) {
			final Matcher m = CEDICT.matcher(l);
			if (!m.matches() || !m.group(4).matches("(?:.*/)?surname [A-Z].*") || m.group(1).length() > 2)
				continue;
			final String[] syl = m.group(3).split(" ");
			if (syl.length != m.group(1).length())
				continue;
			final StringBuilder py = new StringBuilder();
			final List<List<String>> wg = new ArrayList<>();
			for (int i = 0; i < syl.length; i++) {
				final String s = syl[i].toLowerCase().replaceAll("\\d", "");
				py.append(s.replace("u:", "u"));
				wg.add(wadeGiles(m.group(1).charAt(i), s));
			}
			final Set<String> spellings = new LinkedHashSet<>();
			spellings.add(py.toString());
			if (py.toString().contains("u") && m.group(3).contains("u:")) {
				spellings.add(py.toString().replace("u", "yu"));
				spellings.add(py.toString().replace("u", "v"));
			}
			for (String w : cartesian(wg))
				spellings.add(w);
			for (String h : new String[] { m.group(1), m.group(2) })
				zhSurname.computeIfAbsent(h, k -> new LinkedHashSet<>()).addAll(spellings);
		}
	}

	/** Wade-Giles of a character in the reading given, from pinyin4j's parallel arrays. */
	static List<String> wadeGiles(char c, String pinyin) {
		try {
			final String[] hy = PinyinHelper.toHanyuPinyinStringArray(c);
			final String[] wg = PinyinHelper.toWadeGilesPinyinStringArray(c);
			if (hy == null || wg == null)
				return List.of();
			final List<String> out = new ArrayList<>();
			for (int i = 0; i < hy.length && i < wg.length; i++)
				if (hy[i].replaceAll("\\d", "").replace("u:", "u").equals(pinyin.replace("u:", "u")))
					out.add(wg[i].replaceAll("[\\d'’`]", "").replace("u:", "u").toLowerCase());
			return out;
		} catch (Exception e) {
			return List.of();
		}
	}

	static List<String> cartesian(List<List<String>> parts) {
		List<String> acc = List.of("");
		for (List<String> p : parts) {
			if (p.isEmpty())
				return List.of();
			final List<String> next = new ArrayList<>();
			for (String a : acc)
				for (String b : p)
					next.add(a + b);
			acc = next;
		}
		return acc;
	}

	/** Hand-written: the Cantonese, Hokkien/Teochew and other customary spellings of common surnames. */
	void loadDialectSurnames(Path p) throws IOException {
		for (String l : Files.readAllLines(p, StandardCharsets.UTF_8)) {
			if (l.isBlank() || l.startsWith("#"))
				continue;
			final String[] f = l.split("\t");
			for (String h : new String[] { f[0], T2S.transliterate(f[0]), S2T.transliterate(f[0]) })
				for (String s : f[1].split(","))
					zhSurname.computeIfAbsent(h, k -> new LinkedHashSet<>()).add(s.trim().toLowerCase());
		}
	}

	static final Pattern ENTRY = Pattern.compile("<entry>(.*?)</entry>", Pattern.DOTALL);
	static final Pattern KEB = Pattern.compile("<keb>([^<]+)</keb>");
	static final Pattern REB = Pattern.compile("<reb>([^<]+)</reb>");
	static final Pattern TYPE = Pattern.compile("<name_type>&([a-z]+);</name_type>");

	void loadJmnedict(Path p) throws IOException {
		final String xml = Files.readString(p, StandardCharsets.UTF_8);
		final Matcher e = ENTRY.matcher(xml);
		while (e.find()) {
			final String body = e.group(1);
			final Set<String> types = new HashSet<>();
			for (Matcher t = TYPE.matcher(body); t.find();)
				types.add(t.group(1));
			final boolean surname = types.contains("surname") || types.contains("unclass");
			final boolean given = types.contains("given") || types.contains("fem") || types.contains("masc")
				|| types.contains("unclass");
			if (!surname && !given)
				continue;
			final List<String> readings = new ArrayList<>();
			for (Matcher r = REB.matcher(body); r.find();)
				readings.addAll(romajis(r.group(1)));
			for (Matcher k = KEB.matcher(body); k.find();) {
				if (surname)
					jaSurname.computeIfAbsent(k.group(1), x -> new LinkedHashSet<>()).addAll(readings);
				if (given)
					jaGiven.computeIfAbsent(k.group(1), x -> new LinkedHashSet<>()).addAll(readings);
			}
		}
	}

	/** Kana to the romaji a Latin spelling of a Japanese name uses: Hepburn, long vowels not written. */
	static String romaji(String kana) {
		return foldJapanese(KANA.transliterate(kana).toLowerCase());
	}

	/** The romaji of the kana, with and without the long vowels: Inoue and Ishii write theirs, Sato and Ono do not. */
	static List<String> romajis(String kana) {
		final String full = KANA.transliterate(kana).toLowerCase().replace("'", "");
		final String folded = foldJapanese(full);
		return full.equals(folded) ? List.of(full) : List.of(folded, full);
	}

	static String foldJapanese(String r) {
		return r
			.replace("'", "")
			.replace("ou", "o")
			.replace("oo", "o")
			.replace("uu", "u")
			.replace("aa", "a")
			.replace("ii", "i");
	}

	void loadJrc(Path p) throws IOException {
		final Map<String, List<String[]>> byId = new HashMap<>();
		try (BufferedReader r = new BufferedReader(
			new InputStreamReader(new GZIPInputStream(Files.newInputStream(p)), StandardCharsets.UTF_8))) {
			for (String l; (l = r.readLine()) != null;) {
				final String[] f = l.split("\t");
				if (f.length < 4 || !"P".equals(f[1]))
					continue;
				byId.computeIfAbsent(f[0], k -> new ArrayList<>()).add(f[3].split("\\+"));
			}
		}
		for (List<String[]> variants : byId.values()) {
			final List<String[]> ar = variants.stream().filter(v -> String.join("", v).matches(".*\\p{IsArabic}.*"))
				.collect(Collectors.toList());
			final List<String[]> la = variants.stream()
				.filter(v -> String.join("", v).matches("[\\p{IsLatin}\\-' .]+")).collect(Collectors.toList());
			for (String[] a : ar)
				for (String[] l : la) {
					final String[] lw = latinWords(String.join(" ", l));
					// align word by word only when the two have as many words
					final String[] aw = Arrays.stream(a).flatMap(w -> Arrays.stream(w.split("\\s+")))
						.map(Readings::arabicKey).toArray(String[]::new);
					if (aw.length != lw.length)
						continue;
					for (int i = 0; i < aw.length; i++)
						arWord.computeIfAbsent(aw[i], k -> new HashMap<>()).merge(lw[i], 1, Integer::sum);
				}
		}
	}

	/** An Arabic word without its vowel marks, tatweel and the article. */
	static String arabicKey(String w) {
		String k = w.replaceAll("[\\u064B-\\u065F\\u0670\\u0640]", "").replace('أ', 'ا').replace('إ', 'ا')
			.replace('آ', 'ا').replace('ى', 'ي').replace('ک', 'ك').replace('ی', 'ي');
		return k;
	}

	void loadKorean(Path p) throws IOException {
		for (String l : Files.readAllLines(p, StandardCharsets.UTF_8)) {
			if (l.isBlank() || l.startsWith("#"))
				continue;
			final String[] f = l.split("\t");
			for (String s : f[1].split(","))
				koSurname.computeIfAbsent(f[0], k -> new LinkedHashSet<>()).add(s.trim().toLowerCase());
		}
	}

	// ---------- readings

	static String[] latinWords(String s) {
		return Arrays.stream(ANY.transliterate(s).toLowerCase().split("[^a-z]+")).filter(w -> w.length() > 0)
			.toArray(String[]::new);
	}

	/** The words of the ICU transliteration, as the matching has them today. */
	static Set<String> baseline(String name) {
		return Arrays.stream(latinWords(name)).filter(w -> w.length() > 1)
			.collect(Collectors.toCollection(LinkedHashSet::new));
	}

	static boolean has(String s, String script) {
		return s.matches("(?s).*\\p{Is" + script + "}.*");
	}

	/** The words a Latin spelling of the name may use: the baseline's, and what the dictionaries add. */
	Set<String> readings(String name) {
		final Set<String> words = new LinkedHashSet<>(baseline(name));
		final String native_ = name.replaceAll("[\\p{IsLatin}]", " ").trim();
		if (has(name, "Hangul"))
			words.addAll(korean(native_));
		else if (has(name, "Hiragana") || has(name, "Katakana"))
			words.addAll(japanese(native_));
		else if (has(name, "Han")) {
			words.addAll(chinese(native_));
			words.addAll(japanese(native_));
		} else if (has(name, "Arabic"))
			words.addAll(arabic(native_));
		return words;
	}

	Set<String> chinese(String name) {
		final Set<String> out = new LinkedHashSet<>();
		final String[] parts = name.replaceAll("[^\\p{IsHan}]+", " ").trim().split(" ");
		for (String part : parts) {
			if (part.isEmpty())
				continue;
			// a part of its own may be the surname alone, written after the given name or apart from it
			if (part.length() <= 2 && zhSurname.containsKey(part))
				out.addAll(zhSurname.get(part));
			if (part.length() <= 3)
				out.addAll(cantonese(part));
			// a given name written apart, before or after the surname: Zhiyuan, Chih-yuan
			if (part.length() >= 2 && part.length() <= 3) {
				final List<String> syl = Arrays.stream(latinWords(part)).collect(Collectors.toList());
				out.addAll(syl);
				out.add(String.join("", syl));
				final List<List<String>> wg = new ArrayList<>();
				for (int i = 0; i < part.length() && i < syl.size(); i++)
					wg.add(wadeGiles(part.charAt(i), syl.get(i)));
				out.addAll(cartesian(wg));
			}
			// the surname is the first one or two characters; a two-character one first
			for (int n = Math.min(2, part.length() - 1); n >= 1; n--) {
				final Set<String> sur = zhSurname.get(part.substring(0, n));
				if (sur == null)
					continue;
				out.addAll(sur);
				final String given = part.substring(n);
				final List<String> syl = Arrays.stream(latinWords(given)).collect(Collectors.toList());
				out.addAll(syl);
				out.add(String.join("", syl)); // Weiming
				final List<List<String>> wg = new ArrayList<>();
				for (int i = 0; i < given.length() && i < syl.size(); i++)
					wg.add(wadeGiles(given.charAt(i), syl.get(i)));
				out.addAll(cartesian(wg)); // Wei-ming as weiming
				for (List<String> w : wg)
					out.addAll(w);
				out.addAll(cantonese(given));
				break;
			}
		}
		return out;
	}

	final Map<Character, String> jyutping = new HashMap<>();

	/** The Hong Kong spellings of a Cantonese reading, from Unihan's jyutping. */
	Set<String> cantonese(String han) {
		final List<List<String>> parts = new ArrayList<>();
		for (char c : han.toCharArray()) {
			final String j = jyutping.get(c);
			if (j == null)
				return Set.of();
			parts.add(hongKong(j));
		}
		final Set<String> out = new LinkedHashSet<>();
		for (List<String> p : parts)
			out.addAll(p);
		final List<String> joined = cartesian(parts);
		if (joined.size() <= 200)
			out.addAll(joined);
		return out;
	}

	static List<String> hongKong(String jp) {
		String s = jp.replaceAll("\\d", "");
		final Set<String> v = new LinkedHashSet<>();
		String init = "", fin = s;
		for (String i : new String[] { "gw", "kw", "ng", "b", "p", "m", "f", "d", "t", "n", "l", "g", "k", "h", "w", "z", "c", "s", "j" })
			if (s.startsWith(i) && s.length() > i.length()) {
				init = i;
				fin = s.substring(i.length());
				break;
			}
		final Map<String, String[]> inits = Map.of("z", new String[] { "ch", "ts", "tz", "j" }, "c",
			new String[] { "ch", "ts", "tsz" }, "j", new String[] { "y", "" }, "gw", new String[] { "kw", "gw" }, "g",
			new String[] { "k", "g" }, "d", new String[] { "t", "d" }, "b", new String[] { "p", "b" }, "s",
			new String[] { "s", "sh" });
		final Map<String, String[]> fins = new HashMap<>();
		fins.put("aa", new String[] { "a", "ah" });
		fins.put("i", new String[] { "i", "ee", "ze", "yi", "e" });
		fins.put("yu", new String[] { "u", "yu", "ue" });
		fins.put("eoi", new String[] { "ui", "eui", "ue" });
		fins.put("eon", new String[] { "un", "eun" });
		fins.put("eot", new String[] { "ut" });
		fins.put("oeng", new String[] { "eung", "eong", "oeng" });
		fins.put("oek", new String[] { "euk", "eok" });
		fins.put("ou", new String[] { "o", "ou", "oh" });
		fins.put("ei", new String[] { "ei", "ee", "i" });
		fins.put("u", new String[] { "u", "oo" });
		fins.put("ung", new String[] { "ung", "oong", "ong" });
		fins.put("uk", new String[] { "uk", "ook" });
		fins.put("o", new String[] { "o", "oh" });
		fins.put("aau", new String[] { "au", "ow" });
		fins.put("aai", new String[] { "ai", "aai" });
		fins.put("ing", new String[] { "ing", "eng" });
		fins.put("ik", new String[] { "ik", "ek" });
		fins.put("im", new String[] { "im", "iem" });
		fins.put("in", new String[] { "in", "een" });
		fins.put("e", new String[] { "e", "eh" });
		final String[] is = inits.getOrDefault(init, new String[] { init });
		final String[] fs = fins.getOrDefault(fin, new String[] { fin.replace("aa", "a") });
		for (String a : is)
			for (String b : fs)
				if (!(a + b).isEmpty())
					v.add((a + b).replace("yy", "y"));
		return new ArrayList<>(v);
	}

	Set<String> japanese(String name) {
		final Set<String> out = new LinkedHashSet<>();
		final String[] parts = name.split("[\\s,，、・]+");
		if (parts.length >= 2) {
			for (String part : parts) {
				out.addAll(kanaOr(part, jaSurname));
				out.addAll(kanaOr(part, jaGiven));
			}
		} else if (parts.length == 1 && !parts[0].isEmpty()) {
			final String n = parts[0];
			boolean split = false;
			for (int i = 1; i < n.length(); i++) {
				final Set<String> s = jaSurname.get(n.substring(0, i));
				final Set<String> g = jaGiven.get(n.substring(i));
				if (s != null && g != null && s.size() * g.size() <= 400) {
					out.addAll(s);
					out.addAll(g);
					split = true;
				}
			}
			if (!split)
				out.addAll(kuromoji(n));
		}
		return out;
	}

	Set<String> kanaOr(String part, Map<String, Set<String>> dict) {
		if (part.matches("[\\p{IsKatakana}ー]+")) {
			// katakana writes a foreign name as it sounds: its consonants are what a Latin spelling shares
			final Set<String> out = new LinkedHashSet<>(romajis(part));
			out.add("^" + kanaKey(romaji(part)));
			return out;
		}
		if (part.matches("[\\p{IsHiragana}\\p{IsKatakana}ー]+"))
			return new LinkedHashSet<>(romajis(part));
		final Set<String> d = dict.get(part);
		return d == null ? kuromoji(part) : d;
	}

	/** The library has no morphological analyser: a name JMnedict cannot split gets no Japanese reading. */
	Set<String> kuromoji(String s) {
		return new LinkedHashSet<>();
	}

	Set<String> korean(String name) {
		final Set<String> out = new LinkedHashSet<>();
		for (String part : name.replaceAll("[^\\p{IsHangul}]+", " ").trim().split(" ")) {
			if (part.isEmpty())
				continue;
			final List<String> syl = part.chars().mapToObj(c -> HANGUL.transliterate(String.valueOf((char) c)))
				.collect(Collectors.toList());
			out.addAll(syl);
			out.add(String.join("", syl));
			// the part is the surname alone, written after the given name or apart from it
			if (part.length() <= 2 && koSurname.containsKey(part))
				out.addAll(koSurname.get(part));
			// the part starts with a surname of two syllables, or of one: what follows is the given name
			int given = 0;
			if (part.length() >= 3 && koSurname.containsKey(part.substring(0, 2)))
				given = 2;
			else if (part.length() >= 2 && koSurname.containsKey(part.substring(0, 1)))
				given = 1;
			if (given > 0)
				out.addAll(koSurname.get(part.substring(0, given)));
			// the given name: the part after a surname, or a part of two or three syllables that has none
			if (given > 0 || part.length() <= 3) {
				final List<List<String>> variants = syl.subList(given, syl.size()).stream().map(Readings::koreanSyllable)
					.collect(Collectors.toList());
				for (List<String> v : variants)
					out.addAll(v);
				final List<String> joined = cartesian(variants);
				if (joined.size() <= 600)
					out.addAll(joined);
			}
		}
		return out;
	}

	/** The spellings of one syllable in Revised romanization, as names write it in the other customary ways. */
	static List<String> koreanSyllable(String rr) {
		final Set<String> v = new LinkedHashSet<>();
		v.add(rr);
		final String[][] vowels = { { "yeo", "you", "yo", "yeo" }, { "eo", "u", "o", "ou", "eo" },
			{ "eu", "u", "eu" }, { "ae", "e", "ai", "ae" }, { "oe", "oi", "oe" }, { "ui", "ee", "i", "ui", "eui" },
			{ "wo", "weo", "wo" }, { "u", "oo", "u" }, { "i", "ee", "i" } };
		final Set<String> byVowel = new LinkedHashSet<>(v);
		for (String[] f : vowels)
			for (String s : new ArrayList<>(byVowel))
				if (s.contains(f[0]))
					for (int i = 1; i < f.length; i++)
						byVowel.add(s.replace(f[0], f[i]));
		v.addAll(byVowel);
		final String[][] initials = { { "g", "k" }, { "d", "t" }, { "b", "p" }, { "j", "ch" }, { "s", "sh" },
			{ "n", "r" }, { "l", "r" }, { "r", "l" } };
		for (String s : new ArrayList<>(v))
			for (String[] f : initials)
				if (s.startsWith(f[0]) && !s.startsWith(f[1]))
					v.add(f[1] + s.substring(f[0].length()));
		// a syllable without an initial consonant: u, a and o as names write them
		for (String s : new ArrayList<>(v)) {
			if (s.startsWith("u"))
				v.add("w" + s);
			if (s.startsWith("oo"))
				v.add("w" + s);
			if (s.equals("a") || s.equals("o"))
				v.add(s + "h");
		}
		// a final consonant written as it sounds
		for (String s : new ArrayList<>(v)) {
			if (s.endsWith("g") && !s.endsWith("ng"))
				v.add(s.substring(0, s.length() - 1) + "k");
			if (s.endsWith("b"))
				v.add(s.substring(0, s.length() - 1) + "p");
		}
		return v.stream().limit(32).collect(Collectors.toList());
	}

	/** Revised romanization to the spelling most names use: McCune-Reischauer-like vowels and consonants. */
	static String foldKorean(String rr) {
		return rr.replace("eo", "u").replace("eu", "u").replace("ae", "e").replace("oo", "u").replace("ee", "i");
	}

	Set<String> arabic(String name) {
		final Set<String> out = new LinkedHashSet<>();
		final List<String> ws = Arrays.stream(name.replaceAll("[^\\p{IsArabic}\\s\\u200C]", " ").split("[\\s\\u200C]+"))
			.filter(w -> !w.isEmpty()).collect(Collectors.toList());
		for (int i = 0; i < ws.size(); i++) {
			out.add(abjad(ws.get(i)));
			// Persian writes a compound apart that a Latin spelling joins: Hasan zadeh, Hasanzadeh
			if (i + 1 < ws.size())
				out.add(abjad(ws.get(i) + ws.get(i + 1)));
		}
		for (String w : ws) {
			out.addAll(aligned(w));
			// without the article
			if (w.startsWith("ال") && w.length() > 3)
				out.addAll(aligned(w.substring(2)));
		}
		return out;
	}

	/**
	 * The Latin words JRC-Names aligns with an Arabic word, seen at least twice and starting with the consonant the
	 * transliteration starts with: an alignment by position goes wrong when two variants order their words apart.
	 */
	List<String> aligned(String w) {
		final Map<String, Integer> m = arWord.get(arabicKey(w));
		if (m == null)
			return List.of();
		final String first = skeleton(ANY.transliterate(w).toLowerCase().replaceAll("[^a-z]", ""));
		return m.entrySet().stream().filter(e -> e.getValue() >= 2)
			.filter(e -> {
				final String sk = skeleton(e.getKey());
				return first.isEmpty() || sk.isEmpty() || sk.charAt(0) == first.charAt(0)
					|| (first.charAt(0) == 'h' || sk.charAt(0) == 'h');
			})
			.sorted((a, b) -> b.getValue() - a.getValue()).limit(4).map(Map.Entry::getKey)
			.collect(Collectors.toList());
	}

	/**
	 * The consonant skeleton of an Arabic-script word, in the classes {@link #skeleton} puts a Latin spelling in: the
	 * vowel letters, ain and hamza left out, the letters Persian pronounces alike taken together.
	 */
	static String abjad(String w) {
		final StringBuilder b = new StringBuilder();
		final String k = arabicKey(w);
		for (int i = 0; i < k.length(); i++) {
			final char c = k.charAt(i);
			final boolean last = i == k.length() - 1;
			switch (c) {
				case 'ب': b.append('b'); break;
				case 'پ': b.append('p'); break;
				case 'ت': case 'ط': b.append('t'); break;
				case 'ث': case 'س': case 'ص': b.append('s'); break;
				case 'ج': b.append('j'); break;
				case 'چ': b.append('c'); break;
				case 'ح': b.append('h'); break;
				case 'ه': case 'ة': if (!last) b.append('h'); break;
				case 'خ': b.append('x'); break;
				case 'د': b.append('d'); break;
				case 'ذ': case 'ز': case 'ض': case 'ظ': case 'ژ': b.append('z'); break;
				case 'ر': b.append('r'); break;
				case 'ش': b.append('$'); break;
				case 'غ': case 'ق': b.append('q'); break;
				case 'ف': b.append('f'); break;
				case 'ك': case 'ک': b.append('k'); break;
				case 'گ': b.append('g'); break;
				case 'ل': b.append('l'); break;
				case 'م': b.append('m'); break;
				case 'ن': b.append('n'); break;
				default: // ا و ي ع ء: vowels and what a Latin spelling leaves out
			}
		}
		String s = b.toString().replaceAll("(.)\\1+", "$1");
		if (s.startsWith("l") && k.startsWith("ال") && s.length() > 3)
			s = s.substring(1);
		return "~" + s;
	}

	/**
	 * The consonants of a name as katakana keeps them: r and l one sound, b and v, s, z and ts, the vowels katakana
	 * adds after each consonant left out with the others.
	 */
	static String kanaKey(String latin) {
		String s = latin.toLowerCase().replaceAll("[^a-z~]", "");
		s = s.replace("ph", "f").replace("th", "s").replace("ck", "k").replace("tsu", "s").replace("ts", "s")
			.replace("sh", "s").replace("ch", "c").replace("j", "z").replace("x", "ks").replace("q", "k");
		s = s.replace('l', 'r').replace('v', 'b').replace('z', 's').replace('c', 'k').replace('w', 'u');
		s = s.replaceAll("[aeiouy~]", "").replaceAll("(.)\\1+", "$1");
		return s;
	}

	/**
	 * Whether a word of a Latin spelling is among the readings: as a word, or by the consonant skeleton of an
	 * Arabic-script word or the consonant key of a katakana one.
	 */
	static boolean matches(Set<String> readings, String latinWord) {
		if (readings.contains(latinWord))
			return true;
		final boolean abjad = readings.stream().anyMatch(r -> r.startsWith("~"));
		for (String r : readings) {
			// an Arabic-script name: the Latin words JRC-Names gives it, compared by skeleton too
			if (abjad && !r.startsWith("~") && !r.startsWith("^")) {
				final String sk = skeleton(latinWord);
				if (!sk.isEmpty() && sk.equals(skeleton(r)))
					return true;
			}
			if (r.startsWith("~")) {
				final String sk = skeleton(latinWord);
				if (sk.length() >= 2 && sk.equals(r.substring(1)))
					return true;
			} else if (r.startsWith("^")) {
				final String k = kanaKey(latinWord);
				if (k.length() >= 2 && k.equals(r.substring(1)))
					return true;
			}
		}
		return false;
	}

	/** Consonant skeleton of a Latin word, the way an abjad writes it. */
	static String skeleton(String w) {
		String s = w.toLowerCase();
		if (s.startsWith("~"))
			return s.substring(1);
		s = s.replace("kh", "x").replace("sh", "$").replace("ch", "c").replace("zh", "z").replace("th", "t")
			.replace("dh", "z").replace("gh", "q").replace("ph", "f").replace("dj", "j").replace("ou", "u");
		if (s.endsWith("h") && s.length() > 2)
			s = s.substring(0, s.length() - 1);
		s = s.replaceAll("[aeiouywv']", "").replaceAll("(.)\\1+", "$1");
		return s;
	}
}
