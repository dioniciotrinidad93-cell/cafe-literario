package com.cafetecnologico.literario;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Lector: lee el libro en voz alta con la voz del teléfono.
 * El texto se carga por partes y se lee por fragmentos cortos, de modo que la
 * pausa es exacta y el progreso se guarda en el dispositivo en cada fragmento.
 */
public class LectorActivity extends Activity
        implements TextToSpeech.OnInitListener, AudioManager.OnAudioFocusChangeListener {

    // Cuántos fragmentos se dejan en cola por delante para que no haya cortes.
    static final int ADELANTE = 3;

    String id;
    Libro.Meta meta;
    int parte;
    int frag;
    List<String> fragmentos = new ArrayList<>();

    TextToSpeech tts;
    boolean ttsListo;
    boolean leyendo;
    boolean reiniciarVoz;
    int generacion;
    int colaHasta;
    float velocidad = 1.0f;

    final Handler ui = new Handler(Looper.getMainLooper());
    AudioManager audio;
    AudioFocusRequest pedidoFoco;
    PowerManager.WakeLock wake;

    TextView tvTitulo;
    TextView tvEstado;
    TextView tvFragmento;
    TextView tvVelocidad;
    Button btnPlay;

    // ------------------------------------------------------------------
    // Ciclo de vida
    // ------------------------------------------------------------------

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        id = getIntent().getStringExtra("id");
        meta = (id == null) ? null : Libro.cargarMeta(new File(Libro.dirLibros(this), id));
        if (meta == null) {
            Toast.makeText(this, "No se encontró el libro.", Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        int[] p = Libro.leerProgreso(this, id);
        parte = Math.min(p[0], meta.partes - 1);
        velocidad = Libro.prefs(this).getFloat("velocidad", 1.0f);
        audio = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        construirInterfaz();
        cargarParte(parte, p[1]);
        tts = new TextToSpeech(this, this);
    }

    @Override
    protected void onPause() {
        super.onPause();
        guardar();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (reiniciarVoz && meta != null) {
            // Volvió de los ajustes de voz del teléfono: se reinicia la voz para tomar el cambio.
            reiniciarVoz = false;
            pausar();
            ttsListo = false;
            if (tts != null) {
                tts.shutdown();
            }
            tts = new TextToSpeech(this, this);
        }
    }

    @Override
    protected void onDestroy() {
        leyendo = false;
        generacion++;
        if (tts != null) {
            tts.stop();
            tts.shutdown();
            tts = null;
        }
        soltarRecursos();
        guardar();
        super.onDestroy();
    }

    // ------------------------------------------------------------------
    // Interfaz (hecha por código; todo con texto, sin depender de iconos)
    // ------------------------------------------------------------------

    int dp(int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics());
    }

    TextView texto(String t, int sp, boolean encabezado) {
        TextView tv = new TextView(this);
        tv.setText(t);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(10);
        tv.setLayoutParams(lp);
        if (encabezado && Build.VERSION.SDK_INT >= 28) {
            tv.setAccessibilityHeading(true);
        }
        return tv;
    }

    Button boton(String t, View.OnClickListener l) {
        Button bt = new Button(this);
        bt.setText(t);
        bt.setAllCaps(false);
        bt.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        bt.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(8);
        bt.setLayoutParams(lp);
        bt.setMinHeight(dp(56));
        return bt;
    }

    void construirInterfaz() {
        ScrollView sv = new ScrollView(this);
        LinearLayout raiz = new LinearLayout(this);
        raiz.setOrientation(LinearLayout.VERTICAL);
        int m = dp(16);
        raiz.setPadding(m, m, m, m);
        sv.addView(raiz);

        tvTitulo = texto(meta.titulo, 22, true);
        tvEstado = texto("", 16, false);
        tvFragmento = texto("", 20, false);
        btnPlay = boton("Reproducir", v -> alternar());

        raiz.addView(tvTitulo);
        raiz.addView(tvEstado);
        raiz.addView(tvFragmento);
        raiz.addView(btnPlay);
        raiz.addView(boton("Fragmento anterior", v -> moverFragmento(-1)));
        raiz.addView(boton("Fragmento siguiente", v -> moverFragmento(1)));
        raiz.addView(boton("Parte anterior", v -> moverParte(-1)));
        raiz.addView(boton("Parte siguiente", v -> moverParte(1)));
        raiz.addView(boton("Ir a una parte", v -> irAParte()));

        tvVelocidad = texto("", 16, false);
        textoVelocidad();
        raiz.addView(tvVelocidad);
        raiz.addView(boton("Velocidad más lenta", v -> cambiarVelocidad(-0.25f)));
        raiz.addView(boton("Velocidad más rápida", v -> cambiarVelocidad(0.25f)));

        raiz.addView(boton("Ajustes de voz del teléfono", v -> abrirAjustesVoz()));
        raiz.addView(boton("Volver a mis libros", v -> finish()));

        setContentView(sv);
        mostrar();
    }

    void textoVelocidad() {
        tvVelocidad.setText("Velocidad de lectura: " + String.format(Locale.getDefault(), "%.2f", velocidad));
    }

    void mostrar() {
        if (tvFragmento == null) return;
        tvFragmento.setText(fragmentos.isEmpty() ? "Esta parte no tiene texto." : fragmentos.get(frag));
        int[] p = {parte, frag, Math.max(1, fragmentos.size())};
        tvEstado.setText(meta.nombreParte(parte) + " de " + meta.partes
                + ". Fragmento " + (frag + 1) + " de " + Math.max(1, fragmentos.size())
                + ". Avance " + Libro.porcentaje(meta, p) + " por ciento.");
    }

    void actualizarBoton() {
        btnPlay.setText(leyendo ? "Pausa" : "Reproducir");
    }

    void avisar(String t) {
        if (!leyendo && tvEstado != null) tvEstado.announceForAccessibility(t);
    }

    // ------------------------------------------------------------------
    // Carga por partes
    // ------------------------------------------------------------------

    void cargarParte(int p, int f) {
        List<String> lista;
        while (true) {
            try {
                lista = Libro.fragmentar(Libro.leerParte(this, id, p));
            } catch (IOException e) {
                lista = new ArrayList<>();
            }
            if (!lista.isEmpty() || p >= meta.partes - 1) break;
            p++;
            f = 0;
        }
        parte = p;
        fragmentos = lista;
        frag = fragmentos.isEmpty() ? 0 : Math.max(0, Math.min(f, fragmentos.size() - 1));
        mostrar();
    }

    void guardar() {
        if (meta == null || id == null) return;
        Libro.guardarProgreso(this, id, parte, frag, Math.max(1, fragmentos.size()));
    }

    // ------------------------------------------------------------------
    // Voz
    // ------------------------------------------------------------------

    @Override
    public void onInit(int status) {
        if (status != TextToSpeech.SUCCESS || tts == null) {
            if (tvEstado != null) {
                tvEstado.setText("No se pudo iniciar la voz del teléfono. Revisa los ajustes de voz.");
            }
            return;
        }
        ttsListo = true;
        tts.setSpeechRate(velocidad);
        tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
            @Override
            public void onStart(String uid) {
                final int[] gk = analizar(uid);
                if (gk != null) ui.post(() -> alIniciar(gk[0], gk[1]));
            }

            @Override
            public void onDone(String uid) {
                final int[] gk = analizar(uid);
                if (gk != null) ui.post(() -> alTerminar(gk[0], gk[1]));
            }

            @Override
            public void onError(String uid) {
                final int[] gk = analizar(uid);
                if (gk != null) ui.post(() -> alFallar(gk[0]));
            }
        });
    }

    /** Los identificadores son "g<generacion>_<fragmento>". */
    static int[] analizar(String uid) {
        try {
            int g = uid.indexOf('_');
            return new int[]{Integer.parseInt(uid.substring(1, g)), Integer.parseInt(uid.substring(g + 1))};
        } catch (Exception e) {
            return null;
        }
    }

    void alternar() {
        if (leyendo) pausar();
        else reproducir();
    }

    void reproducir() {
        if (!ttsListo || tts == null) {
            Toast.makeText(this, "La voz del teléfono todavía no está lista. Intenta de nuevo en un momento.",
                    Toast.LENGTH_LONG).show();
            return;
        }
        if (fragmentos.isEmpty()) return;
        pedirFoco();
        tomarWake();
        leyendo = true;
        actualizarBoton();
        hablarDesde(frag);
    }

    void pausar() {
        leyendo = false;
        generacion++;
        if (tts != null) tts.stop();
        guardar();
        soltarRecursos();
        if (btnPlay != null) actualizarBoton();
    }

    void hablarDesde(int i) {
        generacion++;
        tts.stop();
        colaHasta = i - 1;
        for (int k = i; k < fragmentos.size() && k < i + ADELANTE; k++) encolar(k);
    }

    void encolar(int k) {
        colaHasta = k;
        tts.speak(fragmentos.get(k), TextToSpeech.QUEUE_ADD, null, "g" + generacion + "_" + k);
    }

    void alIniciar(int gen, int k) {
        if (gen != generacion || !leyendo || k >= fragmentos.size()) return;
        frag = k;
        mostrar();
        guardar();
        while (colaHasta < k + ADELANTE - 1 && colaHasta + 1 < fragmentos.size()) {
            encolar(colaHasta + 1);
        }
    }

    void alTerminar(int gen, int k) {
        if (gen != generacion || !leyendo) return;
        if (k < fragmentos.size() - 1) return;
        // Se terminó la parte: se carga la siguiente.
        if (parte + 1 < meta.partes) {
            cargarParte(parte + 1, 0);
            guardar();
            if (fragmentos.isEmpty()) terminarLibro();
            else hablarDesde(0);
        } else {
            terminarLibro();
        }
    }

    void terminarLibro() {
        leyendo = false;
        generacion++;
        soltarRecursos();
        actualizarBoton();
        guardar();
        tvEstado.announceForAccessibility("Fin del libro.");
    }

    void alFallar(int gen) {
        if (gen != generacion || !leyendo) return;
        leyendo = false;
        generacion++;
        if (tts != null) tts.stop();
        soltarRecursos();
        actualizarBoton();
        tvEstado.setText("Hubo un problema con la voz. Revisa los ajustes de voz del teléfono.");
    }

    // ------------------------------------------------------------------
    // Movimiento
    // ------------------------------------------------------------------

    void moverFragmento(int d) {
        if (fragmentos.isEmpty()) return;
        int nf = frag + d;
        if (nf >= fragmentos.size()) {
            if (parte + 1 >= meta.partes) {
                avisar("Es el final del libro.");
                return;
            }
            cargarParte(parte + 1, 0);
        } else if (nf < 0) {
            if (parte == 0) {
                avisar("Es el principio del libro.");
                return;
            }
            cargarParte(parte - 1, Integer.MAX_VALUE);
        } else {
            frag = nf;
            mostrar();
        }
        guardar();
        if (leyendo) hablarDesde(frag);
    }

    void moverParte(int d) {
        int np = parte + d;
        if (np < 0) {
            avisar("Es el principio del libro.");
            return;
        }
        if (np >= meta.partes) {
            avisar("Es el final del libro.");
            return;
        }
        cargarParte(np, 0);
        guardar();
        if (leyendo) hablarDesde(frag);
        else avisar(meta.nombreParte(parte));
    }

    void irAParte() {
        String[] items = new String[meta.partes];
        for (int i = 0; i < meta.partes; i++) items[i] = meta.nombreParte(i);
        new AlertDialog.Builder(this)
                .setTitle("Ir a una parte")
                .setItems(items, (dlg, which) -> {
                    cargarParte(which, 0);
                    guardar();
                    if (leyendo) hablarDesde(frag);
                    else avisar(meta.nombreParte(parte));
                })
                .setNegativeButton("Cancelar", null)
                .show();
    }

    void cambiarVelocidad(float delta) {
        float v = Math.round((velocidad + delta) * 100f) / 100f;
        v = Math.max(0.5f, Math.min(3.0f, v));
        velocidad = v;
        Libro.prefs(this).edit().putFloat("velocidad", v).apply();
        if (ttsListo && tts != null) tts.setSpeechRate(v);
        textoVelocidad();
        if (leyendo) hablarDesde(frag);
        else avisar("Velocidad " + String.format(Locale.getDefault(), "%.2f", v));
    }

    void abrirAjustesVoz() {
        reiniciarVoz = true;
        try {
            startActivity(new Intent("com.android.settings.TTS_SETTINGS"));
        } catch (Exception e) {
            try {
                startActivity(new Intent(Settings.ACTION_SETTINGS));
            } catch (Exception e2) {
                reiniciarVoz = false;
                Toast.makeText(this, "No se pudieron abrir los ajustes.", Toast.LENGTH_LONG).show();
            }
        }
    }

    // ------------------------------------------------------------------
    // Foco de audio y batería
    // ------------------------------------------------------------------

    @Override
    public void onAudioFocusChange(int cambio) {
        if (cambio == AudioManager.AUDIOFOCUS_LOSS || cambio == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
            if (leyendo) ui.post(this::pausar);
        }
    }

    boolean pedirFoco() {
        if (audio == null) return true;
        int r;
        if (Build.VERSION.SDK_INT >= 26) {
            if (pedidoFoco == null) {
                pedidoFoco = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                        .setAudioAttributes(new AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_MEDIA)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                                .build())
                        .setOnAudioFocusChangeListener(this)
                        .build();
            }
            r = audio.requestAudioFocus(pedidoFoco);
        } else {
            r = audio.requestAudioFocus(this, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN);
        }
        return r == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
    }

    void soltarFoco() {
        if (audio == null) return;
        if (Build.VERSION.SDK_INT >= 26) {
            if (pedidoFoco != null) audio.abandonAudioFocusRequest(pedidoFoco);
        } else {
            audio.abandonAudioFocus(this);
        }
    }

    void tomarWake() {
        try {
            if (wake == null) {
                PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
                wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "cafeliterario:lectura");
                wake.setReferenceCounted(false);
            }
            if (!wake.isHeld()) wake.acquire(6 * 60 * 60 * 1000L);
        } catch (Exception e) {
            // si no se puede, la lectura sigue sin bloqueo de batería
        }
    }

    void soltarWake() {
        try {
            if (wake != null && wake.isHeld()) wake.release();
        } catch (Exception e) {
            // nada
        }
    }

    void soltarRecursos() {
        soltarFoco();
        soltarWake();
    }
}
