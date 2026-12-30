package micropolis.port

import android.webkit.WebView

private const val TIPS_URL = "file:///android_asset/manual/tips.html"

/** The first help page: the bundled tips.html, or this Spanish text on a Spanish phone. */
internal fun WebView.loadTips() {
    if (txt("en", "es") == "es") loadDataWithBaseURL(TIPS_URL, TIPS_ES, "text/html", "utf-8", TIPS_URL)
    else loadUrl(TIPS_URL)
}

private const val TIPS_ES = """<!DOCTYPE html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">
<style>body{font-family:sans-serif;background:#12161C;color:#EEF2F6;margin:16px;line-height:1.45}h2{font-size:1.1em;color:#F5A623;margin-top:1.4em}a{color:#F5A623}li{margin:.3em 0}</style></head><body>
<p>Eres el alcalde. Crea zonas, conéctalas, dales luz y ten contenta a la gente. La ciudad crece sola cuando tiene lo que necesita.</p>
<h2>Tu primera ciudad</h2>
<ol>
<li><b>Energía:</b> construye una central de carbón.</li>
<li><b>Zonas:</b> pon cerca Viviendas, Comercios e Industria, con más viviendas que del resto.</li>
<li><b>Cable:</b> une cada zona con la central. Las zonas que se tocan comparten la luz.</li>
<li><b>Carreteras:</b> la gente tiene que poder ir de casa a las tiendas y al trabajo.</li>
<li><b>Pulsa ▶</b> y añade las zonas que pidan los mensajes.</li>
</ol>
<h2>Controles</h2>
<ul>
<li>Con Mover, un dedo desplaza el mapa. Con dos dedos haces zoom.</li>
<li>Carretera, tren y cable: arrastra para trazar una línea recta.</li>
<li>Edificios: arrastra el contorno y levanta el dedo.</li>
<li>Deshacer quita lo último y devuelve el dinero.</li>
</ul>
<h2>Terreno</h2>
<p>En las herramientas tienes Agua, Tierra y Bosque para dibujar el paisaje.</p>
<h2>Emergencias</h2>
<ul>
<li>Si hay un incendio, salen camiones de cada parque de bomberos <b>unido a la carretera</b>.</li>
<li>En Ciudad → Servicios puedes mejorar bomberos y policía.</li>
<li>Con la policía en nivel 2 o más, las patrullas pueden espantar al monstruo.</li>
<li>Con la app cerrada no salen vehículos.</li>
</ul>
<h2>Consejos</h2>
<ul>
<li>Aleja la industria de las viviendas: contamina.</li>
<li>La policía reduce la delincuencia; los bomberos frenan los incendios.</li>
<li>Impuestos por encima del 9 % frenan el crecimiento.</li>
<li>El tren contamina menos que las carreteras con tráfico.</li>
</ul>
<h2>Manual original (en inglés)</h2>
<p><a href="index.html">Abrir el manual</a></p>
</body></html>"""
