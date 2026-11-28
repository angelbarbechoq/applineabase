// Planta solar Llacao Nave 1 en Transformadores (maqueta aprobada por el usuario el 27-11-2026,
// reportes/maqueta-solar-transformadores.html). Dos partes:
//  - PlantaSolar.rama(el, resumen, vista): despues de cada render del unifilar agrega la rama de la planta solar (paneles,
//    medidor de SolisCloud y cable a la empresa electrica, sin pasar por el medidor principal), su tarjeta y la leyenda.
//  - Clic en la rama o la tarjeta: ventana con Mensual, Inversores, Generado y facturado y Por franja horaria. Los
//    datos se piden a la vista (vista.$server.datosSolar / curvaSolar), que los lee de los Excel de SolisCloud y de la
//    hoja $EERCS del libro de medicion. Graficos en amCharts 5 (am5, am5xy y am5themes_Animated ya son globales).
if (!window.PlantaSolar) {
  window.PlantaSolar = (function () {
    const CSS = `
.ps-clic { cursor: pointer; }
.ps-fondo { position: fixed; inset: 0; background: rgba(30,30,44,.45); display: none; align-items: flex-start; justify-content: center;
  padding: 40px 16px; overflow: auto; z-index: 1000; font: 14px/1.4 "Segoe UI", Roboto, Helvetica, Arial, sans-serif; color: #1E1E2C; }
.ps-fondo.abierta { display: flex; }
.ps { background: #fff; border-radius: 12px; width: min(1000px, 100%); box-shadow: 0 10px 40px rgba(0,0,0,.25); }
.ps * { box-sizing: border-box; }
.ps-cab { display: flex; justify-content: space-between; align-items: flex-start; gap: 12px; padding: 16px 20px; border-bottom: 1px solid #E4E6EC; }
.ps-cab h2 { margin: 0; font-size: 18px; }
.ps-cab .sub { font-size: 12.5px; color: #6C7383; }
.ps-cerrar { border: 0; background: #F4F5F8; border-radius: 8px; padding: 6px 12px; cursor: pointer; font: inherit; }
.ps-tabs { display: flex; flex-wrap: wrap; gap: 4px; padding: 0 20px; border-bottom: 1px solid #E4E6EC; }
.ps-tabs button { border: 0; background: none; padding: 10px 12px; font: inherit; color: #6C7383; cursor: pointer; border-bottom: 3px solid transparent; }
.ps-tabs button.activa { color: #1E1E2C; font-weight: 600; border-bottom-color: #D99A00; }
.ps-cuerpo { padding: 16px 20px 20px; }
.ps-tarjetas { display: flex; flex-wrap: wrap; gap: 10px; margin-bottom: 12px; }
.ps-t { flex: 1 1 170px; border: 1px solid #E4E6EC; border-left: 5px solid var(--c); border-radius: 10px; padding: 8px 12px; }
.ps-t .t { font-size: 12px; color: #6C7383; }
.ps-t .v { font-size: 20px; font-weight: 700; font-variant-numeric: tabular-nums; }
.ps-ley { display: flex; flex-wrap: wrap; justify-content: center; gap: 6px 18px; font-size: 12px; margin-top: 6px; }
.ps-ley span { display: inline-flex; align-items: center; gap: 6px; } .ps-ley i { display: inline-block; width: 22px; }
.ps table { border-collapse: collapse; width: 100%; font-variant-numeric: tabular-nums; font-size: 13px; }
.ps th, .ps td { padding: 5px 8px; border-bottom: 1px solid #E4E6EC; text-align: right; white-space: nowrap; }
.ps th { color: #6C7383; font-weight: 600; font-size: 12px; white-space: normal; vertical-align: bottom; }
.ps th:first-child, .ps td:first-child { text-align: left; }
.ps-etq { display: inline-block; padding: 1px 8px; border-radius: 10px; font-weight: 600; font-size: 12px; }
.ps-rojo { background: #FDECEE; color: #C23440; } .ps-gris { background: #EEF0F3; color: #6C7383; }
.ps-sel { display: flex; gap: 8px; align-items: center; margin-bottom: 10px; font-size: 13px; }
.ps select { font: inherit; padding: 4px 8px; border: 1px solid #C3C7D0; border-radius: 6px; }
.ps-pie { font-size: 12px; color: #6C7383; margin-top: 8px; }
.ps-error { background: #FDECEE; color: #C23440; border-radius: 8px; padding: 8px 12px; margin-bottom: 10px; font-size: 13px; }
.ps-cargando { padding: 40px; text-align: center; color: #6C7383; }
`;
    const SOLAR = "#D99A00", SOLAR_OSC = "#8A5A00", SOLAR_CLARO = "#F2C75C";
    // En la curva del dia, los inversores en grises azulados finos para que el total dorado resalte.
    const GRISES = [0x2F4B7C, 0x6C7383, 0xA9AFBD];
    const MESES = ["Enero", "Febrero", "Marzo", "Abril", "Mayo", "Junio", "Julio", "Agosto", "Septiembre", "Octubre", "Noviembre", "Diciembre"];
    const MES3 = ["Ene", "Feb", "Mar", "Abr", "May", "Jun", "Jul", "Ago", "Sep", "Oct", "Nov", "Dic"];
    const DSEM = ["dom", "lun", "mar", "mié", "jue", "vie", "sáb"];
    const FRANJAS = ["A", "B", "C", "D"];

    const n0 = v => v == null ? "—" : Math.round(v).toLocaleString("en-US");
    const esc = s => String(s == null ? "" : s).replace(/[&<>"]/g, c => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;" }[c]));
    const suma = l => l.reduce((a, b) => a + (b || 0), 0);
    const nombreMes = ym => MESES[+ym.slice(5) - 1] + " " + ym.slice(0, 4);
    // Diferencia de lo facturado sobre lo generado: "+58,926" kWh y "+60 %"
    const difKwh = (f, g) => (f - g >= 0 ? "+" : "−") + n0(Math.abs(f - g));
    const difPct = (f, g) => { const p = Math.round((f / g - 1) * 100); return (p >= 0 ? "+" : "−") + Math.abs(p) + " %"; };

    let vista = null, V = null, fondo = null;
    const roots = {};
    let hechos = {};

    function estilos() {
      if (document.getElementById("ps-estilos")) return;
      const st = document.createElement("style");
      st.id = "ps-estilos";
      st.textContent = CSS;
      document.head.appendChild(st);
    }

    // ---------------- Rama en el diagrama ----------------

    // Panel en perspectiva (4 x 2 celdas) sobre su soporte, con un sol chico arriba a la derecha.
    function panelSolar() {
      const A = [984, 10], B = [1072, 10], C = [1050, 48], D = [962, 48];
      const mix = (p, q, t) => [p[0] + (q[0] - p[0]) * t, p[1] + (q[1] - p[1]) * t];
      let s = `<line x1="995" y1="48" x2="991" y2="64" stroke="#6C7383" stroke-width="2.5"/><line x1="1040" y1="48" x2="1044" y2="64" stroke="#6C7383" stroke-width="2.5"/>`;
      s += `<line x1="978" y1="64" x2="1058" y2="64" stroke="#6C7383" stroke-width="2.5" stroke-linecap="round"/>`;
      s += `<path d="M${A} L${B} L${C} L${D} Z" fill="#2F4B7C" stroke="#1E1E2C" stroke-width="1.5" stroke-linejoin="round"/>`;
      for (let i = 1; i < 4; i++) { const p = mix(A, B, i / 4), q = mix(D, C, i / 4); s += `<line x1="${p[0]}" y1="${p[1]}" x2="${q[0]}" y2="${q[1]}" stroke="#DCE6F5" stroke-width="1"/>`; }
      const p = mix(A, D, .5), q = mix(B, C, .5);
      s += `<line x1="${p[0]}" y1="${p[1]}" x2="${q[0]}" y2="${q[1]}" stroke="#DCE6F5" stroke-width="1"/>`;
      s += `<path d="M${A} L${B}" stroke="#8FB0E0" stroke-width="1.5"/>`;
      s += `<circle cx="1088" cy="24" r="6" fill="${SOLAR}"/>`;
      for (let k = 0; k < 8; k++) { const a = k * Math.PI / 4; s += `<line x1="${1088 + 8 * Math.cos(a)}" y1="${24 + 8 * Math.sin(a)}" x2="${1088 + 11 * Math.cos(a)}" y2="${24 + 11 * Math.sin(a)}" stroke="${SOLAR}" stroke-width="1.8" stroke-linecap="round"/>`; }
      return s;
    }

    function rama(el, r, v) {
      estilos();
      vista = v;
      const svg = el.querySelector(".ut-esquema svg");
      if (!svg) return;
      const valor = r.kwh == null ? "sin datos descargados" : `${n0(r.kwh)} kWh el ${r.dia}`;
      let g = `<g class="ps-clic"><title>Planta solar Llacao Nave 1: ver la generación por mes</title>`;
      g += `<rect x="640" y="0" width="460" height="106" fill="transparent"/>`;
      // cable desde los paneles hasta la empresa electrica: entra por el costado, no pasa por el medidor principal
      g += `<path class="ut-cable" d="M630 29 H973"/>`;
      if (r.kwh != null) {
        g += `<path class="ut-flujo" stroke="${SOLAR}" d="M973 29 L632 29"/>`;
        g += `<path d="M-11,-9 L11,-9 L0,10 Z" transform="translate(700 29) rotate(90)" fill="${SOLAR}" stroke="#fff" stroke-width="2"/>`;
      }
      g += `<circle cx="820" cy="29" r="15" fill="#fff" stroke="#1E1E2C" stroke-width="2"/><text x="820" y="34" text-anchor="middle" font-weight="700" font-size="13">M</text>`;
      g += `<text x="820" y="62" text-anchor="middle" class="chico">Medidor SolisCloud</text>`;
      g += `<text x="820" y="80" text-anchor="middle" class="valor" style="fill:${SOLAR}">${esc(valor)}</text>`;
      g += panelSolar();
      g += `<text x="1018" y="84" text-anchor="middle" font-weight="700">Planta solar Llacao Nave 1</text>`;
      g += `<text x="1018" y="100" text-anchor="middle" class="chico">Bodegas Llacao · ${r.kwp} kWp</text>`;
      g += `</g>`;
      svg.insertAdjacentHTML("beforeend", g);
      svg.lastElementChild.addEventListener("click", abrir);
      const tarjetas = el.querySelector(".ut-tarjetas");
      if (tarjetas) {
        tarjetas.insertAdjacentHTML("beforeend", `<div class="ut-tarjeta ps-clic" style="border-left-color:${SOLAR}"><div class="t">Planta solar · Bodegas Llacao</div>`
          + `<div class="v">${r.kwh == null ? "sin datos" : n0(r.kwh) + " kWh"}</div><div class="d">${r.kwh == null ? "" : "generado el " + esc(r.dia) + ", último día descargado"}</div></div>`);
        tarjetas.lastElementChild.addEventListener("click", abrir);
      }
      const ley = el.querySelector(".ut-leyenda");
      if (ley) ley.insertAdjacentHTML("beforeend", `<span style="--c:${SOLAR}">Planta solar</span>`);
    }

    // ---------------- Ventana ----------------

    function crearVentana() {
      if (fondo) return;
      fondo = document.createElement("div");
      fondo.className = "ps-fondo";
      fondo.innerHTML = `<div class="ps" role="dialog" aria-label="Planta solar Llacao Nave 1">
  <div class="ps-cab"><div><h2>Planta solar Llacao Nave 1</h2><div class="sub" id="ps-sub"></div></div>
   <button class="ps-cerrar" type="button">Cerrar</button></div>
  <div class="ps-tabs">
   <button class="activa" data-p="dias">Mensual</button><button data-p="inv">Inversores</button>
   <button data-p="emp">Generado y facturado</button><button data-p="franja">Por franja horaria</button>
  </div>
  <div class="ps-cuerpo"><div id="ps-errores"></div><div id="ps-cargando" class="ps-cargando">Leyendo los archivos de SolisCloud y el libro de medición…</div>
   <section data-p="dias" hidden>
    <div class="ps-sel">Mes <select id="ps-mesDias"></select></div>
    <div class="ps-tarjetas">
     <div class="ps-t" style="--c:${SOLAR}"><div class="t" id="ps-diasTitulo"></div><div class="v" id="ps-diasTotal"></div></div>
     <div class="ps-t" style="--c:${SOLAR}"><div class="t">Promedio por día</div><div class="v" id="ps-diasProm"></div></div>
     <div class="ps-t" style="--c:#3BB273"><div class="t">Mejor día</div><div class="v" id="ps-diasMejor"></div></div>
     <div class="ps-t" style="--c:#E8505B"><div class="t">Peor día</div><div class="v" id="ps-diasPeor"></div></div>
    </div>
    <div id="ps-diasAviso"></div>
    <div id="ps-grafDias" style="height:240px"></div>
    <div class="ps-sel" style="margin-top:10px"><b id="ps-diaTitulo"></b></div>
    <div id="ps-grafDia" style="height:270px"></div>
    <div id="ps-leyDia" class="ps-ley"></div>
    <div class="ps-pie" id="ps-pieDias"></div>
   </section>
   <section data-p="inv" hidden>
    <div class="ps-tarjetas" id="ps-invTarjetas"></div>
    <div class="ps-sel"><b id="ps-invMesesTitulo"></b></div>
    <div id="ps-grafInvMes" style="height:240px"></div>
    <div class="ps-sel" style="margin-top:10px"><b id="ps-invMesTitulo"></b></div>
    <div id="ps-grafInvDel" style="height:200px"></div>
    <div class="ps-sel" style="margin-top:10px"><b id="ps-mpptTitulo"></b></div>
    <div id="ps-grafMppt" style="height:220px"></div>
    <div class="ps-pie">Generado por mes: informes mensuales de inversores de SolisCloud. Entradas: promedio de 10:00 a 14:00 del último día con informe de 5 minutos; "sin paneles" es una entrada sin paneles conectados.</div>
   </section>
   <section data-p="emp" hidden>
    <div class="ps-tarjetas" id="ps-empTarjetas"></div>
    <div id="ps-grafEmp" style="height:300px"></div>
    <table id="ps-tablaEmp"></table>
    <div class="ps-pie">Lo entregado a la red no puede ser mayor que lo generado: la diferencia indica un error de medición o de cálculo en la factura. Generado: informes de inversores de SolisCloud. Entregado y descuento: factura de la empresa (hoja $EERCS del libro de medición), por mes de consumo.</div>
   </section>
   <section data-p="franja" hidden>
    <div class="ps-sel">Mes <select id="ps-mesFranja"></select></div>
    <table id="ps-tablaFranja"></table>
    <div class="ps-pie">A lunes a viernes 08:00-18:00 · B lunes a viernes 18:00-22:00 · C lunes a viernes 22:00-08:00 y sábado, domingo y feriado 22:00-18:00 · D sábado, domingo y feriado 18:00-22:00. El generado por franja sale de la curva de 5 minutos de SolisCloud y de los feriados cargados en la aplicación.</div>
   </section>
  </div></div>`;
      document.body.appendChild(fondo);
      fondo.querySelector(".ps-cerrar").addEventListener("click", cerrar);
      fondo.addEventListener("click", e => { if (e.target === fondo) cerrar(); });
      fondo.querySelectorAll(".ps-tabs button").forEach(b => b.addEventListener("click", () => mostrar(b.dataset.p)));
    }

    const $ = id => document.getElementById(id);

    function abrir() {
      estilos();
      crearVentana();
      fondo.classList.add("abierta");
      if (!vista || !vista.$server) return;
      $("ps-cargando").hidden = false;
      fondo.querySelectorAll(".ps-cuerpo section").forEach(s => s.hidden = true);
      vista.$server.datosSolar().then(txt => {
        V = JSON.parse(txt);
        hechos = {};
        preparar();
        $("ps-cargando").hidden = true;
        mostrar(fondo.querySelector(".ps-tabs button.activa").dataset.p);
      }).catch(e => { $("ps-cargando").textContent = "No se pudieron leer los datos: " + e; });
    }

    function cerrar() {
      if (!fondo) return;
      fondo.classList.remove("abierta");
      Object.keys(roots).forEach(k => { roots[k].dispose(); delete roots[k]; });
      hechos = {};
    }

    function mostrar(p) {
      fondo.querySelectorAll(".ps-tabs button").forEach(b => b.classList.toggle("activa", b.dataset.p === p));
      fondo.querySelectorAll(".ps-cuerpo section").forEach(s => s.hidden = s.dataset.p !== p);
      if (!V || hechos[p]) return;
      hechos[p] = true;
      // Los graficos se crean con la pestana a la vista (amCharts necesita el tamano del contenedor).
      if (p === "dias") graficoDias();
      if (p === "inv") graficosInversores();
      if (p === "emp") graficoEmpresa();
      if (p === "franja") franja();
    }

    // ---------------- Datos ----------------

    let INV = [], MESES_DIAS = [], GEN_MES = {}, EMP = {}, REF = 0;

    function preparar() {
      INV = V.inversores.map(i => i.corto);
      $("ps-sub").textContent = `Bodegas Llacao · ${V.kwp} kWp · ${INV.length} inversores de ${V.kwInversor} kW · inyecta a la red de media tensión de la empresa, sin pasar por el medidor principal de la planta 1`
        + (V.hasta ? ` · datos descargados de SolisCloud hasta el ${V.hasta}` : " · sin archivos de SolisCloud");
      $("ps-errores").innerHTML = (V.errores || []).map(e => `<div class="ps-error">${esc(e)}</div>`).join("");
      // Dias por mes y kWh por mes de cada inversor (dias del informe mensual, o el total del informe anual)
      const porMes = {};
      V.dias.forEach(d => { (porMes[d.f.slice(0, 7)] = porMes[d.f.slice(0, 7)] || []).push(d); });
      MESES_DIAS = Object.keys(porMes).sort();
      GEN_MES = {};
      MESES_DIAS.forEach(ym => {
        GEN_MES[ym] = INV.map((_, k) => suma(porMes[ym].map(d => d.kwh[k])));
      });
      Object.entries(V.mesesAnual || {}).forEach(([ym, l]) => { GEN_MES[ym] = l.map(x => x || 0); });
      V.porMes = porMes;
      EMP = {};
      (V.empresa || []).forEach(e => { EMP[e.mes] = e; });
      // Referencia para comparar inversores: el que mas genero en el ultimo ano con datos
      const anio = Object.keys(GEN_MES).sort().slice(-1)[0];
      const tot = INV.map((_, k) => suma(Object.keys(GEN_MES).filter(m => anio && m.startsWith(anio.slice(0, 4))).map(m => GEN_MES[m][k])));
      REF = tot.indexOf(Math.max(...tot));
      const sel = $("ps-mesDias");
      sel.innerHTML = MESES_DIAS.map(m => `<option value="${m}">${nombreMes(m)}</option>`).join("");
      sel.value = MESES_DIAS[MESES_DIAS.length - 1] || "";
      sel.onchange = graficoDias;
      const conFactura = Object.keys(EMP).filter(m => EMP[m].factura && EMP[m].inyectado).sort();
      const selF = $("ps-mesFranja");
      selF.innerHTML = conFactura.map(m => `<option value="${m}">${nombreMes(m)}</option>`).join("");
      selF.value = conFactura[conFactura.length - 1] || "";
      selF.onchange = franja;
    }

    // ---------------- amCharts ----------------

    function nuevoRoot(id) {
      if (roots[id]) roots[id].dispose();
      const root = am5.Root.new(id);
      root.setThemes([am5themes_Animated.new(root)]);
      root.numberFormatter.set("numberFormat", "#,###");
      roots[id] = root;
      return root;
    }
    function graficoXY(root) {
      const chart = root.container.children.push(am5xy.XYChart.new(root, { panX: false, panY: false, wheelX: "none", wheelY: "none", paddingLeft: 0 }));
      chart.set("cursor", am5xy.XYCursor.new(root, { behavior: "none" }));
      return chart;
    }
    function ejeCategorias(root, chart, campo) {
      const r = am5xy.AxisRendererX.new(root, { minGridDistance: 20 });
      r.grid.template.set("visible", false);
      r.labels.template.setAll({ fontSize: 12, fill: am5.color(0x6C7383) });
      return chart.xAxes.push(am5xy.CategoryAxis.new(root, { categoryField: campo, renderer: r }));
    }
    function ejeValores(root, chart, sufijo) {
      const r = am5xy.AxisRendererY.new(root, {});
      r.labels.template.setAll({ fontSize: 12, fill: am5.color(0x6C7383) });
      return chart.yAxes.push(am5xy.ValueAxis.new(root, { min: 0, renderer: r, numberFormat: "#,### '" + sufijo + "'" }));
    }
    function columnas(root, chart, x, y, campoX, campoY, nombre, color, ancho) {
      const s = chart.series.push(am5xy.ColumnSeries.new(root, { name: nombre, xAxis: x, yAxis: y, valueYField: campoY, categoryXField: campoX,
        fill: am5.color(color), stroke: am5.color(color),
        tooltip: am5.Tooltip.new(root, { labelText: "{categoryX}: {name} {valueY.formatNumber('#,###')} kWh" }) }));
      s.columns.template.setAll({ width: am5.percent(ancho), cornerRadiusTL: 4, cornerRadiusTR: 4, strokeOpacity: 0 });
      return s;
    }
    // Mismo patron en todas las pestanas: un solo color, lo elegido lleno y lo demas claro; clic para elegir.
    function seleccionable(s, esElegido, alElegir) {
      s.columns.template.setAll({ cursorOverStyle: "pointer" });
      s.columns.template.adapters.add("fillOpacity", (o, t) => t.dataItem && esElegido(t.dataItem.dataContext) ? 1 : 0.45);
      s.columns.template.events.on("click", e => {
        alElegir(e.target.dataItem.dataContext);
        s.columns.each(c => c.set("fillOpacity", esElegido(c.dataItem.dataContext) ? 1 : 0.45));
      });
    }
    function etiquetaArriba(root, s, texto, tam) {
      s.bullets.push(() => am5.Bullet.new(root, { locationY: 1, sprite: am5.Label.new(root, { text: texto, textAlign: "center", centerX: am5.p50, centerY: am5.p100, populateText: true, fontSize: tam }) }));
    }

    // ---------------- Mensual ----------------

    let diaSel = null;
    function graficoDias() {
      const ym = $("ps-mesDias").value, dias = (V.porMes || {})[ym];
      if (!dias) return;
      const mes2 = ym.slice(5);
      const datos = dias.map(x => {
        const f = new Date(+x.f.slice(0, 4), +x.f.slice(5, 7) - 1, +x.f.slice(8, 10));
        return { dia: DSEM[f.getDay()] + " " + x.f.slice(8, 10), f: x.f, kwh: x.kwh, curva: x.curva, t: suma(x.kwh) };
      });
      const tot = suma(datos.map(x => x.t));
      const mejor = datos.reduce((a, b) => b.t > a.t ? b : a), peor = datos.reduce((a, b) => b.t < a.t ? b : a);
      $("ps-diasTitulo").textContent = `Generado del ${+datos[0].f.slice(8)} al ${datos[datos.length - 1].f.slice(8)}-${mes2}`;
      $("ps-diasTotal").textContent = n0(tot) + " kWh";
      $("ps-diasProm").textContent = n0(tot / datos.length) + " kWh";
      $("ps-diasMejor").innerHTML = n0(mejor.t) + ` kWh<div class="t" style="font-weight:400">${mejor.dia}-${mes2}</div>`;
      $("ps-diasPeor").innerHTML = n0(peor.t) + ` kWh<div class="t" style="font-weight:400">${peor.dia}-${mes2}</div>`;
      // Dias en que un inversor dio menos del 80 % del que mas dio (parada o falla)
      const raros = datos.filter(x => { const l = x.kwh.map(v => v || 0), mx = Math.max(...l); return mx > 200 && Math.min(...l) / mx < 0.8; });
      $("ps-diasAviso").innerHTML = raros.length
        ? `<div class="ps-t" style="--c:#E8505B;margin-bottom:10px"><div class="t">Días con un inversor muy por debajo de los otros</div><div>${raros.map(x => {
            const l = x.kwh.map(v => v || 0), k = l.indexOf(Math.min(...l));
            return `${x.dia}-${mes2}: inversor ${INV[k]} ${n0(l[k])} kWh`; }).join(" · ")}</div></div>` : "";
      const conCurva = datos.filter(x => x.curva).length;
      $("ps-pieDias").textContent = `kWh de cada día, suma de los ${INV.length} inversores (informes de inversores de SolisCloud). Clic en un día para ver su potencia cada 5 minutos`
        + (conCurva === datos.length ? "." : conCurva ? ` (descargada para ${conCurva} de ${datos.length} días).` : " (este mes no tiene descargado el informe de 5 minutos).");
      const root = nuevoRoot("ps-grafDias"), chart = graficoXY(root);
      const x = ejeCategorias(root, chart, "dia"), y = ejeValores(root, chart, "kWh");
      x.get("renderer").labels.template.setAll({ rotation: -90, centerY: am5.p50, centerX: am5.p100, fontSize: 11 });
      x.data.setAll(datos);
      diaSel = datos[datos.length - 1].f;
      const s = columnas(root, chart, x, y, "dia", "t", "Generado", 0xD99A00, 70);
      s.get("tooltip").set("labelText", "{categoryX}-" + mes2 + ": {valueY.formatNumber('#,###')} kWh · clic para ver el día");
      seleccionable(s, c => c.f === diaSel, c => { diaSel = c.f; graficoDia(); });
      s.data.setAll(datos);
      const r = y.createAxisRange(y.makeDataItem({ value: tot / datos.length }));
      r.get("grid").setAll({ stroke: am5.color(0x1E1E2C), strokeOpacity: .5, strokeDasharray: [4, 4] });
      r.get("label").setAll({ text: "promedio", inside: true, centerY: am5.p100, fontSize: 11, fill: am5.color(0x1E1E2C) });
      graficoDia();
    }

    // Curva de 5 minutos del dia elegido (se pide a la vista solo ese dia)
    function graficoDia() {
      const f = diaSel, d = V.dias.find(x => x.f === f);
      const fecha = new Date(+f.slice(0, 4), +f.slice(5, 7) - 1, +f.slice(8, 10));
      const nombre = DSEM[fecha.getDay()] + " " + f.slice(8, 10) + "-" + f.slice(5, 7);
      const kwh = suma(d.kwh);
      const root = nuevoRoot("ps-grafDia");
      if (!d.curva) {
        $("ps-diaTitulo").textContent = `Potencia del ${nombre} cada 5 minutos · ${n0(kwh)} kWh`;
        root.container.children.push(am5.Label.new(root, { text: "Falta descargar de SolisCloud el informe de 5 minutos de este día.", x: am5.p50, y: am5.p50, centerX: am5.p50, centerY: am5.p50, fontSize: 14, fill: am5.color(0x6C7383) }));
        $("ps-leyDia").innerHTML = "";
        return;
      }
      $("ps-diaTitulo").textContent = `Potencia del ${nombre} cada 5 minutos · ${n0(kwh)} kWh`;
      vista.$server.curvaSolar(f).then(txt => {
        if (diaSel !== f) return;                      // se eligio otro dia mientras llegaba
        const c = JSON.parse(txt);
        if (!c.m) return;
        const filas = c.m.map((m, i) => {
          const o = { m, kw: 0 };
          c.kw.forEach((l, k) => { o["i" + k] = l[i]; o.kw += l[i] || 0; });
          return o;
        });
        const pico = filas.reduce((a, b) => b.kw > a.kw ? b : a);
        const hhmm = m => String(Math.floor(m / 60)).padStart(2, "0") + ":" + String(m % 60).padStart(2, "0");
        $("ps-diaTitulo").textContent = `Potencia del ${nombre} cada 5 minutos · ${n0(kwh)} kWh · máxima ${n0(pico.kw)} kW a las ${hhmm(pico.m)}`;
        const tope = INV.length * V.kwInversor;
        const chart = graficoXY(root);
        chart.setAll({ panX: true, wheelX: "zoomX" });
        chart.get("cursor").set("behavior", "zoomX");
        const base = fecha.getTime();
        const rx = am5xy.AxisRendererX.new(root, { minGridDistance: 70 });
        rx.labels.template.setAll({ fontSize: 12, fill: am5.color(0x6C7383) });
        const x = chart.xAxes.push(am5xy.DateAxis.new(root, { baseInterval: { timeUnit: "minute", count: 5 }, renderer: rx,
          dateFormats: { hour: "HH:mm", minute: "HH:mm" }, periodChangeDateFormats: { hour: "HH:mm" } }));
        const y = ejeValores(root, chart, "kW");
        y.set("max", Math.ceil(tope * 1.07 / 50) * 50); y.set("strictMinMax", true);
        const datos = filas.map(o => Object.assign({}, o, { t: base + o.m * 60000 }));
        const lineasInv = INV.map((n, k) => `\n${n}: {i${k}.formatNumber('#,###')} kW`).join("");
        const s = chart.series.push(am5xy.LineSeries.new(root, { name: "Planta solar", xAxis: x, yAxis: y, valueXField: "t", valueYField: "kw",
          stroke: am5.color(0xD99A00), fill: am5.color(0xD99A00),
          tooltip: am5.Tooltip.new(root, { labelText: "{valueX.formatDate('HH:mm')}\nPlanta solar: {kw.formatNumber('#,###')} kW" + lineasInv }) }));
        s.strokes.template.set("strokeWidth", 2.5);
        s.fills.template.setAll({ visible: true, fillOpacity: 0.18 });
        s.data.setAll(datos);
        INV.forEach((n, k) => {
          const si = chart.series.push(am5xy.LineSeries.new(root, { name: "Inversor " + n, xAxis: x, yAxis: y, valueXField: "t", valueYField: "i" + k, stroke: am5.color(GRISES[k % GRISES.length]) }));
          si.strokes.template.set("strokeWidth", 1);
          si.data.setAll(datos);
        });
        // Maximo de los inversores como serie propia: linea roja punteada, su nombre va en la leyenda (no tapa el eje)
        const max = chart.series.push(am5xy.LineSeries.new(root, { name: "max", xAxis: x, yAxis: y, valueXField: "t", valueYField: "v", stroke: am5.color(0xE8505B) }));
        max.strokes.template.setAll({ strokeWidth: 1.5, strokeDasharray: [5, 4] });
        max.data.setAll([{ t: datos[0].t, v: tope }, { t: datos[datos.length - 1].t, v: tope }]);
        chart.set("scrollbarX", am5.Scrollbar.new(root, { orientation: "horizontal", height: 6 }));
        chart.bottomAxesContainer.children.push(chart.get("scrollbarX"));
        // Leyenda en HTML debajo del grafico: nunca queda encima de las curvas ni de la linea del maximo
        const hex = c => "#" + c.toString(16).padStart(6, "0");
        const item = (color, txt, punteada, grosor) => `<span><i style="border-top:${grosor}px ${punteada ? "dashed" : "solid"} ${color}"></i>${esc(txt)}</span>`;
        $("ps-leyDia").innerHTML = item(SOLAR, "Planta solar", false, 3)
          + INV.map((n, k) => item(hex(GRISES[k % GRISES.length]), "Inversor " + n, false, 1.5)).join("")
          + item("#E8505B", `Máximo de los ${INV.length} inversores (${n0(tope)} kW)`, true, 2);
      });
    }

    // ---------------- Inversores ----------------

    let invMesSel = null, invSel = 0;
    function mesesDelAnio() {
      const todos = Object.keys(GEN_MES).sort();
      const anio = (todos[todos.length - 1] || "").slice(0, 4);
      return todos.filter(m => m.startsWith(anio));
    }
    function pctRef(v, ref) { return ref ? ((v / ref - 1) * 100).toFixed(1).replace(".", ",") + " %" : ""; }

    function graficosInversores() {
      const meses = mesesDelAnio();
      if (!meses.length) return;
      const tot = INV.map((_, k) => suma(meses.map(m => GEN_MES[m][k])));
      const usadas = k => V.mppt ? V.mppt.kw[k].filter(v => v != null && v > 1).length : null;
      $("ps-invTarjetas").innerHTML = INV.map((n, k) =>
        `<div class="ps-t" style="--c:${SOLAR}"><div class="t">Inversor ${esc(n)} · ${meses[0].slice(0, 4)}${V.hasta ? " al " + V.hasta.slice(0, 5) : ""}</div><div class="v">${n0(tot[k])} kWh</div>`
        + `<div class="t">${k === REF ? "el que más generó" : pctRef(tot[k], tot[REF]) + " respecto al " + INV[REF]}${usadas(k) == null ? "" : " · " + usadas(k) + " entradas con paneles"}</div></div>`).join("");
      $("ps-invMesesTitulo").textContent = "Generado por mes · clic en un mes para ver sus inversores";
      const root = nuevoRoot("ps-grafInvMes"), chart = graficoXY(root);
      const datos = meses.map(m => ({ mes: MES3[+m.slice(5) - 1], ym: m, t: suma(GEN_MES[m]) }));
      const x = ejeCategorias(root, chart, "mes"), y = ejeValores(root, chart, "kWh");
      y.set("extraMax", 0.12);
      x.data.setAll(datos);
      if (!invMesSel || !meses.includes(invMesSel)) invMesSel = meses[meses.length - 1];
      const s = columnas(root, chart, x, y, "mes", "t", "Generado", 0xD99A00, 60);
      s.get("tooltip").set("labelText", "{categoryX}: {valueY.formatNumber('#,###')} kWh · clic para ver los inversores");
      seleccionable(s, c => c.ym === invMesSel, c => { invMesSel = c.ym; graficoInvDelMes(); });
      etiquetaArriba(root, s, "{valueY.formatNumber('#,###')}", 11);
      s.data.setAll(datos);
      graficoInvDelMes();
      graficoMppt();
    }
    function graficoInvDelMes() {
      const valores = GEN_MES[invMesSel];
      $("ps-invMesTitulo").textContent = `Cada inversor en ${nombreMes(invMesSel).toLowerCase()} · clic en un inversor para ver sus entradas`;
      const root = nuevoRoot("ps-grafInvDel"), chart = graficoXY(root);
      const datos = INV.map((n, k) => ({ inv: "Inversor " + n, k, v: valores[k],
        p: k === REF ? "el que más generó en el año" : pctRef(valores[k], valores[REF]) + " respecto al " + INV[REF] }));
      const x = ejeCategorias(root, chart, "inv"), y = ejeValores(root, chart, "kWh");
      y.set("extraMax", 0.3);
      x.data.setAll(datos);
      const s = columnas(root, chart, x, y, "inv", "v", "Generado", 0xD99A00, 45);
      s.get("tooltip").set("labelText", "{categoryX}: {valueY.formatNumber('#,###')} kWh · {p}");
      seleccionable(s, c => c.k === invSel, c => { invSel = c.k; graficoMppt(); });
      etiquetaArriba(root, s, "{valueY.formatNumber('#,###')} kWh\n{p}", 12);
      s.data.setAll(datos);
    }
    // Potencia de cada entrada del inversor elegido (10:00 a 14:00 del ultimo dia con informe de 5 minutos)
    function graficoMppt() {
      const root = nuevoRoot("ps-grafMppt");
      if (!V.mppt) {
        $("ps-mpptTitulo").textContent = "Potencia de cada entrada de paneles";
        root.container.children.push(am5.Label.new(root, { text: "Falta descargar de SolisCloud un informe de 5 minutos.", x: am5.p50, y: am5.p50, centerX: am5.p50, centerY: am5.p50, fontSize: 14, fill: am5.color(0x6C7383) }));
        return;
      }
      $("ps-mpptTitulo").textContent = `Potencia de cada entrada de paneles del inversor ${INV[invSel]}, ${V.mppt.f} de 10:00 a 14:00`;
      const chart = graficoXY(root);
      const datos = V.mppt.kw[invSel].map((v, i) => ({ e: "MPPT " + (i + 1), v: v || 0, txt: v != null && v > 1 ? v.toFixed(1).replace(".", ",") : "sin paneles" }));
      const x = ejeCategorias(root, chart, "e"), y = ejeValores(root, chart, "kW");
      y.set("extraMax", 0.15);
      x.data.setAll(datos);
      const s = columnas(root, chart, x, y, "e", "v", "Potencia", 0xD99A00, 60);
      s.get("tooltip").set("labelText", "{categoryX}: {valueY.formatNumber('#.0')} kW");
      etiquetaArriba(root, s, "{txt}", 11);
      s.data.setAll(datos);
    }

    // ---------------- Generado y facturado ----------------

    let empSel = null, seriesEmp = [];
    function graficoEmpresa() {
      const meses = Object.keys(GEN_MES).sort();
      const inyTotal = m => EMP[m] && EMP[m].factura && EMP[m].inyectado ? suma(EMP[m].inyectado) : null;
      const conHoja = meses.filter(m => inyTotal(m) != null);
      const gen = suma(conHoja.map(m => suma(GEN_MES[m]))), iny = suma(conHoja.map(inyTotal));
      const desc = suma(conHoja.map(m => EMP[m].descuento));
      $("ps-empTarjetas").innerHTML =
        `<div class="ps-t" style="--c:${SOLAR}"><div class="t">Generado por los paneles (${conHoja.length} meses con factura)</div><div class="v">${n0(gen)} kWh</div></div>`
        + `<div class="ps-t" style="--c:${SOLAR_OSC}"><div class="t">Entregado a la red según la factura (mismos meses)</div><div class="v">${n0(iny)} kWh</div></div>`
        + `<div class="ps-t" style="--c:#E8505B"><div class="t">La factura registra sobre lo generado</div><div class="v">${gen ? difPct(iny, gen) : "—"}</div></div>`
        + `<div class="ps-t" style="--c:${SOLAR_CLARO}"><div class="t">Descuento en la factura de la planta 1</div><div class="v">$${n0(desc)}</div></div>`;
      const root = nuevoRoot("ps-grafEmp"), chart = graficoXY(root);
      const etiqueta = m => MES3[+m.slice(5) - 1] + (meses[0].slice(0, 4) === meses[meses.length - 1].slice(0, 4) ? "" : " " + m.slice(2, 4));
      const datos = meses.map(m => ({ mes: etiqueta(m), ym: m, gen: suma(GEN_MES[m]), emp: inyTotal(m) }));
      const x = ejeCategorias(root, chart, "mes"), y = ejeValores(root, chart, "kWh");
      x.data.setAll(datos);
      if (!empSel) empSel = conHoja[conHoja.length - 1] || meses[meses.length - 1];
      seriesEmp = [["gen", "Generado por los paneles", 0xD99A00], ["emp", "Entregado a la red según la factura", 0x8A5A00]].map(([c, n, col]) => {
        const s = columnas(root, chart, x, y, "mes", c, n, col, 80);
        seleccionable(s, d => d.ym === empSel, d => elegirMesEmp(d.ym));
        s.data.setAll(datos);
        return s;
      });
      const ley = chart.children.unshift(am5.Legend.new(root, { centerX: am5.p50, x: am5.p50 }));
      ley.data.setAll(chart.series.values);
      let h = "<thead><tr><th>Mes</th><th>Generado (kWh)</th><th>Según factura (kWh)</th>"
        + "<th>Diferencia (kWh)</th><th>Diferencia (%)</th><th>Descuento (USD)</th></tr></thead><tbody>";
      meses.forEach(m => {
        const g = suma(GEN_MES[m]), i = inyTotal(m);
        h += `<tr data-ym="${m}"><td>${nombreMes(m)}</td><td>${n0(g)}</td>`
          + (i == null ? `<td><span class="ps-etq ps-gris">sin factura</span></td><td>—</td><td>—</td><td>—</td>`
            : `<td>${n0(i)}</td><td>${difKwh(i, g)}</td><td><span class="ps-etq ps-rojo">${difPct(i, g)}</span></td><td>${n0(EMP[m].descuento)}</td>`)
          + `</tr>`;
      });
      $("ps-tablaEmp").innerHTML = h + "</tbody>";
      elegirMesEmp(empSel);
    }
    function elegirMesEmp(ym) {
      empSel = ym;
      seriesEmp.forEach(s => s.columns.each(c => c.set("fillOpacity", c.dataItem.dataContext.ym === empSel ? 1 : 0.45)));
      fondo.querySelectorAll("#ps-tablaEmp tbody tr").forEach(tr => tr.style.background = tr.dataset.ym === ym ? "#FFF6DD" : "");
      const selF = $("ps-mesFranja");
      if ([...selF.options].some(o => o.value === ym)) { selF.value = ym; if (hechos.franja) franja(); }
    }

    // ---------------- Por franja horaria ----------------

    function franja() {
      const ym = $("ps-mesFranja").value, e = EMP[ym];
      if (!e) { $("ps-tablaFranja").innerHTML = "<tbody><tr><td>No hay meses con factura cargada en la hoja $EERCS.</td></tr></tbody>"; return; }
      const fr = (V.franjas || {})[ym], completo = fr && fr.diasCurva >= fr.diasMes;
      const gen = GEN_MES[ym] ? suma(GEN_MES[ym]) : null;
      let h = "<thead><tr><th>Franja</th><th>Generado (kWh)</th><th>Según factura (kWh)</th>"
        + "<th>Diferencia (kWh)</th><th>Diferencia (%)</th></tr></thead><tbody>";
      FRANJAS.forEach((f, k) => {
        const g = completo ? fr.kwh[k] : null, i = e.inyectado[k];
        const gTxt = completo ? n0(g) : `<span class="ps-etq ps-gris">${fr ? `curva de ${fr.diasCurva} de ${fr.diasMes} días` : "falta la descarga de 5 minutos"}</span>`;
        h += `<tr><td>${f}</td><td>${gTxt}</td><td>${n0(i)}</td><td>${completo ? difKwh(i, g) : "—"}</td>`
          + `<td>${completo && g >= 1 ? `<span class="ps-etq ps-rojo">${difPct(i, g)}</span>` : "—"}</td></tr>`;
      });
      const iny = suma(e.inyectado);
      h += `<tr><td><b>Total</b></td><td><b>${n0(gen)}</b></td><td><b>${n0(iny)}</b></td><td><b>${gen ? difKwh(iny, gen) : "—"}</b></td>`
        + `<td>${gen ? `<span class="ps-etq ps-rojo">${difPct(iny, gen)}</span>` : "—"}</td></tr>`;
      $("ps-tablaFranja").innerHTML = h + "</tbody>";
    }

    return { rama, abrir };
  })();
}
