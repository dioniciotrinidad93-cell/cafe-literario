package com.cafetecnologico.literario;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.util.List;

/**
 * Pantalla principal de Café Literario: abrir un libro (TXT o EPUB),
 * continuar leyendo y ver la lista de libros con su avance.
 */
public class MainActivity extends Activity {

    static final int PEDIR_LIBRO = 1;

    final Handler ui = new Handler(Looper.getMainLooper());
    LinearLayout lista;
    TextView tvEstado;
    Button btnAbrir;
    boolean importando;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        ScrollView sv = new ScrollView(this);
        LinearLayout raiz = new LinearLayout(this);
        raiz.setOrientation(LinearLayout.VERTICAL);
        int m = dp(16);
        raiz.setPadding(m, m, m, m);
        sv.addView(raiz);

        raiz.addView(texto("Café Literario", 26, true));
        raiz.addView(texto("Lector de libros accesible. Café Tecnológico.", 16, false));

        btnAbrir = boton("Abrir un libro, TXT o EPUB", v -> elegirLibro());
        raiz.addView(btnAbrir);

        tvEstado = texto("", 16, false);
        raiz.addView(tvEstado);

        lista = new LinearLayout(this);
        lista.setOrientation(LinearLayout.VERTICAL);
        raiz.addView(lista);

        setContentView(sv);
    }

    @Override
    protected void onResume() {
        super.onResume();
        refrescarLista();
    }

    // ------------------------------------------------------------------
    // Interfaz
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

    void refrescarLista() {
        lista.removeAllViews();
        List<Libro.Meta> libros = Libro.listar(this);
        if (libros.isEmpty()) {
            lista.addView(texto("Todavía no hay libros. Usa el botón Abrir un libro.", 16, false));
            return;
        }

        // Continuar leyendo: el último libro que se estaba leyendo.
        String ultimo = Libro.prefs(this).getString("ultimo", "");
        for (final Libro.Meta lm : libros) {
            if (lm.id.equals(ultimo)) {
                lista.addView(texto("Continuar leyendo", 20, true));
                lista.addView(boton("Continuar: " + lm.titulo + ". " + avance(lm), v -> leer(lm)));
                break;
            }
        }

        lista.addView(texto("Mis libros", 20, true));
        for (final Libro.Meta lm : libros) {
            lista.addView(boton("Leer: " + lm.titulo + ". " + avance(lm), v -> leer(lm)));
            lista.addView(boton("Eliminar: " + lm.titulo, v -> confirmarEliminar(lm)));
        }
    }

    String avance(Libro.Meta lm) {
        int[] p = Libro.leerProgreso(this, lm.id);
        return "Avance " + Libro.porcentaje(lm, p) + " por ciento.";
    }

    void leer(Libro.Meta lm) {
        Intent i = new Intent(this, LectorActivity.class);
        i.putExtra("id", lm.id);
        startActivity(i);
    }

    void confirmarEliminar(final Libro.Meta lm) {
        new AlertDialog.Builder(this)
                .setTitle("Eliminar libro")
                .setMessage("¿Eliminar " + lm.titulo + "? También se borra dónde te quedaste.")
                .setPositiveButton("Eliminar", (d, w) -> {
                    Libro.eliminar(new File(Libro.dirLibros(this), lm.id));
                    Libro.borrarProgreso(this, lm.id);
                    tvEstado.setText("Libro eliminado: " + lm.titulo + ".");
                    tvEstado.announceForAccessibility("Libro eliminado.");
                    refrescarLista();
                })
                .setNegativeButton("Cancelar", null)
                .show();
    }

    // ------------------------------------------------------------------
    // Abrir un libro
    // ------------------------------------------------------------------

    void elegirLibro() {
        if (importando) return;
        try {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("*/*");
            startActivityForResult(i, PEDIR_LIBRO);
        } catch (Exception e) {
            Toast.makeText(this, "No se pudo abrir el selector de archivos.", Toast.LENGTH_LONG).show();
        }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req != PEDIR_LIBRO || res != RESULT_OK || data == null || data.getData() == null) return;
        importar(data.getData());
    }

    void importar(final Uri uri) {
        importando = true;
        btnAbrir.setEnabled(false);
        tvEstado.setText("Importando el libro. Puede tardar un poco si es muy largo.");
        new Thread(() -> {
            try {
                final Libro.Meta m = Libro.importar(this, uri, t -> ui.post(() -> tvEstado.setText(t)));
                ui.post(() -> terminarImportacion(m, null));
            } catch (Exception e) {
                final String msg = (e.getMessage() == null) ? "Error desconocido." : e.getMessage();
                ui.post(() -> terminarImportacion(null, msg));
            }
        }).start();
    }

    void terminarImportacion(Libro.Meta m, String error) {
        importando = false;
        btnAbrir.setEnabled(true);
        String t;
        if (error != null) {
            t = "No se pudo abrir el libro. " + error;
        } else {
            t = "Libro agregado: " + m.titulo + ". Búscalo en la lista de Mis libros.";
        }
        tvEstado.setText(t);
        tvEstado.announceForAccessibility(t);
        refrescarLista();
    }
}
