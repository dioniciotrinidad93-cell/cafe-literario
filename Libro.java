package com.cafetecnologico.literario;

import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.text.Html;
import android.util.Xml;

import org.json.JSONArray;
import org.json.JSONObject;
import org.xmlpull.v1.XmlPullParser;

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.URLDecoder;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CoderResult;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Todo lo que tiene que ver con los libros: importar TXT y EPUB, partirlos en
 * partes (archivos pequeños en UTF-8), dividir cada parte en fragmentos cortos
 * y guardar el progreso de lectura en el dispositivo.
 */
public class Libro {

    // Tamaño aproximado de cada parte (en caracteres).
    static final int TAM_PARTE = 20000;
    // Si una sección de un EPUB pasa de esto, se parte en varias.
    static final int TAM_MAX_SECCION = 40000;
    // Un fragmento nunca pasa de este tamaño (la voz hace pausas precisas).
    static final int MAX_FRAG = 300;

    public interface Aviso {
        void texto(String t);
    }

    public static class Meta {
        public String id;
        public String titulo;
        public String tipo;
        public int partes;
        public String[] titulos;
        public long fecha;

        public String nombreParte(int i) {
            String t = (titulos != null && i >= 0 && i < titulos.length) ? titulos[i] : "";
            if (t == null || t.isEmpty()) return "Parte " + (i + 1);
            return "Parte " + (i + 1) + ". " + t;
        }
    }

    // ------------------------------------------------------------------
    // Carpetas y metadatos
    // ------------------------------------------------------------------

    static File dirLibros(Context c) {
        File d = new File(c.getFilesDir(), "libros");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    static List<Meta> listar(Context c) {
        List<Meta> r = new ArrayList<>();
        File[] hijos = dirLibros(c).listFiles();
        if (hijos == null) return r;
        for (File d : hijos) {
            Meta m = cargarMeta(d);
            if (m != null) r.add(m);
        }
        Collections.sort(r, (a, b) -> Long.compare(b.fecha, a.fecha));
        return r;
    }

    static Meta cargarMeta(File dir) {
        File f = new File(dir, "meta.json");
        if (!f.exists()) return null;
        try {
            JSONObject o = new JSONObject(leerTodo(f));
            Meta m = new Meta();
            m.id = dir.getName();
            m.titulo = o.optString("titulo", "Libro");
            m.tipo = o.optString("tipo", "txt");
            m.partes = o.optInt("partes", 0);
            m.fecha = o.optLong("fecha", 0);
            if (m.partes <= 0) return null;
            JSONArray ts = o.optJSONArray("titulos");
            m.titulos = new String[m.partes];
            for (int i = 0; i < m.partes; i++) {
                m.titulos[i] = (ts != null && i < ts.length()) ? ts.optString(i, "") : "";
            }
            return m;
        } catch (Exception e) {
            return null;
        }
    }

    static void escribirMeta(File dir, Meta m) throws IOException {
        try {
            JSONObject o = new JSONObject();
            o.put("titulo", m.titulo);
            o.put("tipo", m.tipo);
            o.put("partes", m.partes);
            o.put("fecha", m.fecha);
            JSONArray ts = new JSONArray();
            for (String t : m.titulos) ts.put(t == null ? "" : t);
            o.put("titulos", ts);
            try (OutputStream out = new FileOutputStream(new File(dir, "meta.json"))) {
                out.write(o.toString().getBytes(StandardCharsets.UTF_8));
            }
        } catch (org.json.JSONException e) {
            throw new IOException("No se pudo guardar la información del libro.");
        }
    }

    static String leerParte(Context c, String id, int i) throws IOException {
        File f = new File(new File(dirLibros(c), id), String.format(Locale.US, "b%04d.txt", i + 1));
        return leerTodo(f);
    }

    static void eliminar(File f) {
        if (f.isDirectory()) {
            File[] hijos = f.listFiles();
            if (hijos != null) for (File h : hijos) eliminar(h);
        }
        f.delete();
    }

    static String leerTodo(File f) throws IOException {
        try (InputStream in = new FileInputStream(f)) {
            return new String(leerBytes(in), StandardCharsets.UTF_8);
        }
    }

    static byte[] leerBytes(InputStream in) throws IOException {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] b = new byte[16384];
        int n;
        while ((n = in.read(b)) > 0) bo.write(b, 0, n);
        return bo.toByteArray();
    }

    // ------------------------------------------------------------------
    // Progreso de lectura (se guarda en el dispositivo)
    // ------------------------------------------------------------------

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("cafe_literario", Context.MODE_PRIVATE);
    }

    /** Devuelve {parte, fragmento, totalDeFragmentosDeLaParte}. */
    static int[] leerProgreso(Context c, String id) {
        String s = prefs(c).getString("p_" + id, "0|0|1");
        try {
            String[] x = s.split("\\|");
            return new int[]{
                    Math.max(0, Integer.parseInt(x[0])),
                    Math.max(0, Integer.parseInt(x[1])),
                    Math.max(1, Integer.parseInt(x[2]))};
        } catch (Exception e) {
            return new int[]{0, 0, 1};
        }
    }

    static void guardarProgreso(Context c, String id, int parte, int frag, int totalFrag) {
        prefs(c).edit()
                .putString("p_" + id, parte + "|" + frag + "|" + Math.max(1, totalFrag))
                .putString("ultimo", id)
                .apply();
    }

    static void borrarProgreso(Context c, String id) {
        SharedPreferences.Editor e = prefs(c).edit().remove("p_" + id);
        if (id.equals(prefs(c).getString("ultimo", ""))) e.remove("ultimo");
        e.apply();
    }

    static int porcentaje(Meta m, int[] p) {
        double v = (p[0] + (double) p[1] / Math.max(1, p[2])) / Math.max(1, m.partes);
        return (int) Math.max(0, Math.min(100, Math.floor(v * 100)));
    }

    // ------------------------------------------------------------------
    // Importar
    // ------------------------------------------------------------------

    static Meta importar(Context c, Uri uri, Aviso aviso) throws IOException {
        String nombre = nombreDe(c, uri);
        String minus = nombre.toLowerCase(Locale.ROOT);
        boolean epub = minus.endsWith(".epub");
        boolean txt = minus.endsWith(".txt");
        if (!epub && !txt) {
            throw new IOException("Por ahora solo se pueden abrir libros en formato TXT y EPUB.");
        }
        File tmp = new File(c.getCacheDir(), epub ? "importando.epub" : "importando.txt");
        aviso.texto("Copiando el libro.");
        try (InputStream in = c.getContentResolver().openInputStream(uri);
             OutputStream out = new FileOutputStream(tmp)) {
            if (in == null) throw new IOException("No se pudo leer el archivo.");
            byte[] b = new byte[65536];
            int n;
            while ((n = in.read(b)) > 0) out.write(b, 0, n);
        }

        String id = "l" + System.currentTimeMillis();
        File dir = new File(dirLibros(c), id);
        if (!dir.mkdirs()) {
            tmp.delete();
            throw new IOException("No se pudo crear la carpeta del libro.");
        }
        try {
            Meta m = epub ? importarEpub(tmp, dir, nombre, aviso) : importarTxt(tmp, dir, nombre, aviso);
            m.id = id;
            m.tipo = epub ? "epub" : "txt";
            m.fecha = System.currentTimeMillis();
            escribirMeta(dir, m);
            return m;
        } catch (Exception e) {
            eliminar(dir);
            if (e instanceof IOException) throw (IOException) e;
            throw new IOException("No se pudo leer el libro. " + e.getMessage());
        } finally {
            tmp.delete();
        }
    }

    static String nombreDe(Context c, Uri uri) {
        String n = null;
        try (Cursor cur = c.getContentResolver().query(uri, null, null, null, null)) {
            if (cur != null && cur.moveToFirst()) {
                int i = cur.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (i >= 0) n = cur.getString(i);
            }
        } catch (Exception e) {
            // se usa el respaldo
        }
        if (n == null) n = uri.getLastPathSegment();
        if (n == null) n = "libro";
        return n;
    }

    static String tituloDeArchivo(String nombre) {
        String t = nombre;
        int p = t.lastIndexOf('.');
        if (p > 0) t = t.substring(0, p);
        t = t.replace('_', ' ').trim();
        return t.isEmpty() ? "Libro" : t;
    }

    // ---------------------------- TXT ----------------------------------

    static Meta importarTxt(File tmp, File dir, String nombre, Aviso aviso) throws IOException {
        aviso.texto("Detectando la codificación del texto.");
        Charset cs = detectarCodificacion(tmp);
        aviso.texto("Preparando el libro por partes.");
        int n = 0;
        StringBuilder sb = new StringBuilder();
        try (BufferedReader r = new BufferedReader(
                new InputStreamReader(new FileInputStream(tmp), cs), 1 << 16)) {
            String linea;
            boolean primera = true;
            while ((linea = r.readLine()) != null) {
                if (primera) {
                    if (linea.startsWith("﻿")) linea = linea.substring(1);
                    primera = false;
                }
                linea = limpiarLinea(linea);
                sb.append(linea).append('\n');
                boolean corteBueno = linea.isEmpty() || terminaFrase(linea.charAt(linea.length() - 1));
                if ((sb.length() >= TAM_PARTE && corteBueno) || sb.length() >= TAM_PARTE * 2) {
                    n = escribirParte(dir, n, sb.toString(), null, false);
                    sb.setLength(0);
                }
            }
        }
        if (sb.toString().trim().length() > 0) {
            n = escribirParte(dir, n, sb.toString(), null, false);
        }
        if (n == 0) throw new IOException("El libro no tiene texto.");
        Meta m = new Meta();
        m.titulo = tituloDeArchivo(nombre);
        m.partes = n;
        m.titulos = new String[n];
        Arrays.fill(m.titulos, "");
        return m;
    }

    static String limpiarLinea(String s) {
        return s.replace(' ', ' ').replace("­", "").replace("​", "");
    }

    /**
     * Detecta la codificación del archivo: BOM, luego UTF-8 estricto y, si no
     * es UTF-8 válido, Windows-1252 (la que usan casi todos los TXT en español
     * que no son UTF-8). Así la ñ y las tildes se leen bien.
     */
    static Charset detectarCodificacion(File f) throws IOException {
        try (InputStream in = new BufferedInputStream(new FileInputStream(f))) {
            byte[] cab = new byte[3];
            int n = in.read(cab);
            if (n >= 3 && (cab[0] & 0xFF) == 0xEF && (cab[1] & 0xFF) == 0xBB && (cab[2] & 0xFF) == 0xBF) {
                return StandardCharsets.UTF_8;
            }
            if (n >= 2 && (((cab[0] & 0xFF) == 0xFF && (cab[1] & 0xFF) == 0xFE)
                    || ((cab[0] & 0xFF) == 0xFE && (cab[1] & 0xFF) == 0xFF))) {
                return StandardCharsets.UTF_16;
            }
        }
        CharsetDecoder dec = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        byte[] buf = new byte[1 << 16];
        ByteBuffer bb = ByteBuffer.wrap(buf);
        CharBuffer cb = CharBuffer.allocate(1 << 16);
        int pendientes = 0;
        try (InputStream in = new FileInputStream(f)) {
            while (true) {
                int n = in.read(buf, pendientes, buf.length - pendientes);
                boolean fin = n < 0;
                int total = pendientes + (fin ? 0 : n);
                bb.clear();
                bb.limit(total);
                cb.clear();
                CoderResult r = dec.decode(bb, cb, fin);
                if (r.isError()) return cp1252();
                if (fin) {
                    cb.clear();
                    r = dec.flush(cb);
                    if (r.isError()) return cp1252();
                    break;
                }
                pendientes = bb.remaining();
                System.arraycopy(buf, bb.position(), buf, 0, pendientes);
            }
        }
        return StandardCharsets.UTF_8;
    }

    static Charset cp1252() {
        try {
            return Charset.forName("windows-1252");
        } catch (Exception e) {
            return StandardCharsets.ISO_8859_1;
        }
    }

    static int escribirParte(File dir, int n, String texto, List<String> titulos, boolean conTitulo)
            throws IOException {
        n++;
        File f = new File(dir, String.format(Locale.US, "b%04d.txt", n));
        try (OutputStream o = new FileOutputStream(f)) {
            o.write(texto.getBytes(StandardCharsets.UTF_8));
        }
        if (titulos != null) titulos.add(conTitulo ? tituloDe(texto) : "");
        return n;
    }

    static String tituloDe(String texto) {
        for (String l : texto.split("\n", 8)) {
            String t = l.trim();
            if (!t.isEmpty()) return t.length() <= 80 ? t : "";
        }
        return "";
    }

    // ---------------------------- EPUB ---------------------------------

    static Meta importarEpub(File tmp, File dir, String nombre, Aviso aviso) throws Exception {
        try (ZipFile zf = new ZipFile(tmp)) {
            aviso.texto("Leyendo la estructura del libro.");
            ZipEntry ce = zf.getEntry("META-INF/container.xml");
            if (ce == null) throw new IOException("El archivo EPUB no es válido.");

            String opf = null;
            XmlPullParser p = Xml.newPullParser();
            p.setInput(zf.getInputStream(ce), null);
            int ev;
            while ((ev = p.next()) != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG && "rootfile".equals(p.getName())) {
                    opf = p.getAttributeValue(null, "full-path");
                    if (opf != null) break;
                }
            }
            if (opf == null) throw new IOException("El EPUB no indica dónde está su contenido.");
            ZipEntry oe = zf.getEntry(opf);
            if (oe == null) throw new IOException("Falta el archivo de contenido del EPUB.");

            Map<String, String> hrefs = new HashMap<>();
            Map<String, String> tipos = new HashMap<>();
            List<String> orden = new ArrayList<>();
            String titulo = null;
            p = Xml.newPullParser();
            p.setInput(zf.getInputStream(oe), null);
            while ((ev = p.next()) != XmlPullParser.END_DOCUMENT) {
                if (ev != XmlPullParser.START_TAG) continue;
                String t = p.getName();
                if ("item".equals(t)) {
                    String iid = p.getAttributeValue(null, "id");
                    String h = p.getAttributeValue(null, "href");
                    String mt = p.getAttributeValue(null, "media-type");
                    if (iid != null && h != null) {
                        hrefs.put(iid, h);
                        tipos.put(iid, mt == null ? "" : mt);
                    }
                } else if ("itemref".equals(t)) {
                    String r = p.getAttributeValue(null, "idref");
                    if (r != null) orden.add(r);
                } else if (titulo == null && ("dc:title".equals(t) || "title".equals(t))) {
                    try {
                        titulo = p.nextText();
                    } catch (Exception e) {
                        titulo = null;
                    }
                }
            }

            String base = opf.contains("/") ? opf.substring(0, opf.lastIndexOf('/') + 1) : "";
            List<String> titulos = new ArrayList<>();
            int n = 0;
            int total = orden.size();
            int visto = 0;
            for (String ref : orden) {
                visto++;
                if (visto % 5 == 1) {
                    aviso.texto("Preparando el libro, sección " + visto + " de " + total + ".");
                }
                String h = hrefs.get(ref);
                String mt = tipos.get(ref);
                if (h == null || mt == null || !mt.contains("html")) continue;
                ZipEntry e = buscarEntrada(zf, base, h);
                if (e == null) continue;
                String html;
                try (InputStream in = zf.getInputStream(e)) {
                    html = new String(leerBytes(in), StandardCharsets.UTF_8);
                }
                String texto = htmlATexto(html);
                if (texto.length() < 2) continue;
                boolean primero = true;
                for (String trozo : dividirLargo(texto)) {
                    n = escribirParte(dir, n, trozo, titulos, primero);
                    primero = false;
                }
            }
            if (n == 0) {
                throw new IOException("No se encontró texto en este EPUB. Puede estar protegido o ser un libro de imágenes.");
            }
            Meta m = new Meta();
            m.titulo = (titulo != null && !titulo.trim().isEmpty())
                    ? titulo.trim().replaceAll("\\s+", " ") : tituloDeArchivo(nombre);
            m.partes = n;
            m.titulos = titulos.toArray(new String[0]);
            return m;
        }
    }

    static ZipEntry buscarEntrada(ZipFile zf, String base, String href) {
        String h = href;
        int ancla = h.indexOf('#');
        if (ancla >= 0) h = h.substring(0, ancla);
        ZipEntry e = zf.getEntry(normalizar(base + h));
        if (e != null) return e;
        try {
            String dec = URLDecoder.decode(h.replace("+", "%2B"), "UTF-8");
            return zf.getEntry(normalizar(base + dec));
        } catch (Exception ex) {
            return null;
        }
    }

    static String normalizar(String ruta) {
        List<String> pila = new ArrayList<>();
        for (String s : ruta.split("/")) {
            if (s.isEmpty() || s.equals(".")) continue;
            if (s.equals("..")) {
                if (!pila.isEmpty()) pila.remove(pila.size() - 1);
            } else {
                pila.add(s);
            }
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < pila.size(); i++) {
            if (i > 0) sb.append('/');
            sb.append(pila.get(i));
        }
        return sb.toString();
    }

    static String htmlATexto(String html) {
        html = html.replaceAll("(?is)<head(\\s[^>]*)?>.*?</head>", " ")
                .replaceAll("(?is)<script[^>]*>.*?</script>", " ")
                .replaceAll("(?is)<style[^>]*>.*?</style>", " ");
        String t = Html.fromHtml(html, Html.FROM_HTML_MODE_LEGACY).toString();
        t = t.replace(' ', ' ').replace("￼", "").replace("­", "")
                .replace("​", "").replace("\r", "");
        t = t.replaceAll("[ \t]+\n", "\n").replaceAll("\n{3,}", "\n\n");
        return t.trim();
    }

    static List<String> dividirLargo(String t) {
        List<String> r = new ArrayList<>();
        if (t.length() <= TAM_MAX_SECCION) {
            r.add(t);
            return r;
        }
        StringBuilder sb = new StringBuilder();
        for (String p : t.split("\n")) {
            while (p.length() > TAM_PARTE) {
                int c = p.lastIndexOf(' ', TAM_PARTE);
                if (c <= 0) c = TAM_PARTE;
                if (sb.length() > 0) {
                    r.add(sb.toString());
                    sb.setLength(0);
                }
                r.add(p.substring(0, c));
                p = p.substring(c).trim();
            }
            sb.append(p).append('\n');
            if (sb.length() >= TAM_PARTE) {
                r.add(sb.toString());
                sb.setLength(0);
            }
        }
        if (sb.toString().trim().length() > 0) r.add(sb.toString());
        return r;
    }

    // ------------------------------------------------------------------
    // Fragmentos: oraciones o párrafos cortos para pausar con precisión
    // ------------------------------------------------------------------

    static boolean terminaFrase(char c) {
        return c == '.' || c == '!' || c == '?' || c == '…' || c == ':'
                || c == '»' || c == '”' || c == '"';
    }

    static final Set<String> ABREVIATURAS = new HashSet<>(Arrays.asList(
            "sr", "sra", "srta", "dr", "dra", "lic", "ing", "prof", "pág", "págs",
            "vol", "núm", "art", "cap", "ej", "ud", "uds", "av", "tel", "mr", "mrs", "st"));

    static List<String> fragmentar(String texto) {
        List<String> sal = new ArrayList<>();
        String[] parrafos = texto.split("\n[ \t]*\n");
        for (String par : parrafos) {
            String[] lineas = par.split("\n");
            StringBuilder u = new StringBuilder();
            int ultLen = 0;
            char ultCar = ' ';
            for (String l0 : lineas) {
                String l = l0.trim();
                if (l.isEmpty()) continue;
                if (u.length() > 0) {
                    // Línea larga que no termina en punto: es un renglón cortado, se une.
                    if (ultLen >= 45 && !terminaFrase(ultCar)) {
                        u.append(' ');
                    } else {
                        procesarUnidad(u.toString(), sal);
                        u.setLength(0);
                    }
                }
                u.append(l);
                ultLen = l.length();
                ultCar = l.charAt(l.length() - 1);
            }
            if (u.length() > 0) procesarUnidad(u.toString(), sal);
        }
        return sal;
    }

    static void procesarUnidad(String u, List<String> sal) {
        List<String> oraciones = new ArrayList<>();
        dividirOraciones(u, oraciones);
        StringBuilder buf = new StringBuilder();
        for (String o : oraciones) {
            if (buf.length() > 0) buf.append(' ');
            buf.append(o);
            if (buf.length() >= 40) {
                partirLargo(buf.toString(), sal);
                buf.setLength(0);
            }
        }
        if (buf.length() > 0) partirLargo(buf.toString(), sal);
    }

    static void dividirOraciones(String u, List<String> sal) {
        int n = u.length();
        int ini = 0;
        int i = 0;
        while (i < n) {
            char c = u.charAt(i);
            if (c == '.' || c == '!' || c == '?' || c == '…') {
                int j = i + 1;
                while (j < n && esFin(u.charAt(j))) j++;
                while (j < n && esCierre(u.charAt(j))) j++;
                if (j >= n || Character.isWhitespace(u.charAt(j))) {
                    boolean abrev = (c == '.' && j == i + 1) && esAbreviatura(u, i);
                    if (!abrev && !siguienteMinuscula(u, j)) {
                        String s = u.substring(ini, j).trim();
                        if (!s.isEmpty()) sal.add(s);
                        ini = j;
                    }
                }
                i = j;
            } else {
                i++;
            }
        }
        String resto = u.substring(ini).trim();
        if (!resto.isEmpty()) sal.add(resto);
    }

    static boolean esFin(char c) {
        return c == '.' || c == '!' || c == '?' || c == '…';
    }

    static boolean esCierre(char c) {
        return c == '"' || c == '\'' || c == '”' || c == '’' || c == '»'
                || c == ')' || c == ']';
    }

    static boolean esAbreviatura(String u, int punto) {
        int k = punto;
        while (k > 0 && Character.isLetter(u.charAt(k - 1))) k--;
        String palabra = u.substring(k, punto);
        if (palabra.length() == 1 && Character.isUpperCase(palabra.charAt(0))) return true;
        return ABREVIATURAS.contains(palabra.toLowerCase(Locale.ROOT));
    }

    static boolean siguienteMinuscula(String u, int j) {
        int k = j;
        while (k < u.length() && Character.isWhitespace(u.charAt(k))) k++;
        return k < u.length() && Character.isLowerCase(u.charAt(k));
    }

    static void partirLargo(String s, List<String> sal) {
        s = s.trim();
        while (s.length() > MAX_FRAG) {
            int corte = -1;
            for (int i = MAX_FRAG - 20; i >= 100; i--) {
                char c = s.charAt(i);
                if (c == ',' || c == ';' || c == ':' || c == '—') {
                    corte = i + 1;
                    break;
                }
            }
            if (corte < 0) {
                corte = s.lastIndexOf(' ', MAX_FRAG);
                if (corte <= 0) corte = MAX_FRAG;
            }
            agregar(sal, s.substring(0, corte));
            s = s.substring(corte).trim();
        }
        agregar(sal, s);
    }

    static void agregar(List<String> sal, String s) {
        s = s.trim();
        for (int i = 0; i < s.length(); i++) {
            if (Character.isLetterOrDigit(s.charAt(i))) {
                sal.add(s);
                return;
            }
        }
    }
}
