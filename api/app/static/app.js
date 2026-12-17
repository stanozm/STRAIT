/*
 * STRAIT Reliability Service — web UI logic.
 *
 * Dependency-free (no frameworks, no CDN): plain DOM + <canvas> rendering,
 * served same-origin by the API at /static/app.js. The UI is a pure viewer
 * on top of the public REST endpoints:
 *   GET  /health                GET  /api/v1/models
 *   POST /api/v1/{evaluate,forecast}/{csv,json}
 */
'use strict';

var MAX_PROJECT_DAY = 36525;
var MAX_COMPARE_RANGE_DAYS = 90;
var HISTORY_TAIL_DAYS = 120; // observed days shown next to a forecast

/* ============================ utilities ============================ */

function el(id) { return document.getElementById(id); }

function fmt(v) {
  if (v === null || v === undefined || !Number.isFinite(v)) return '\u2014';
  if (v === 0) return "0";
  var a = Math.abs(v);
  if (a >= 1000) return v.toFixed(0);
  if (a >= 10) return v.toFixed(1);
  if (a >= 1) return v.toFixed(2);
  if (a >= 0.01) return v.toFixed(3);
  if (a >= 0.0001) return v.toFixed(4);
  return v.toExponential(2);
}

function esc(s) {
  return String(s).replace(/[&<>"]/g, function (c) {
    return { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;' }[c];
  });
}

function cumulative(values) {
  var s = 0;
  return values.map(function (v) {
    return (v === null || v === undefined || !Number.isFinite(v)) ? null : (s += v);
  });
}

function csvEscape(v) {
  var s = String(v);
  return /[",\n\r]/.test(s) ? '"' + s.replace(/"/g, '""') + '"' : s;
}

function downloadText(filename, text, mime) {
  var blob = new Blob([text], { type: mime || 'text/plain' });
  var url = URL.createObjectURL(blob);
  var a = document.createElement('a');
  a.href = url;
  a.download = filename;
  document.body.appendChild(a);
  a.click();
  a.remove();
  setTimeout(function () { URL.revokeObjectURL(url); }, 5000);
}

/* ============================ CSV parsing ============================ */

/* Minimal RFC-4180-ish CSV parser (quotes, escaped quotes, CRLF). */
function parseCsv(text) {
  var rows = [], row = [], field = '', inQuotes = false;
  // Ignore blank lines before the header without touching quoted field contents.
  var s = String(text || '').trimStart();
  for (var i = 0; i < s.length; i++) {
    var c = s[i];
    if (inQuotes) {
      if (c === '"') {
        if (s[i + 1] === '"') { field += '"'; i++; }
        else inQuotes = false;
      } else field += c;
    } else if (c === '"') {
      inQuotes = true;
    } else if (c === ',') {
      row.push(field); field = '';
    } else if (c === '\n' || c === '\r') {
      if (c === '\r' && s[i + 1] === '\n') i++;
      row.push(field); field = '';
      if (row.length > 1 || row[0] !== '') rows.push(row);
      row = [];
    } else {
      field += c;
    }
  }
  if (field !== '' || row.length) {
    row.push(field);
    if (row.length > 1 || row[0] !== '') rows.push(row);
  }
  return rows;
}

/*
 * Derive the observed daily failure-count history from the uploaded CSV
 * (grouping events by DaysSinceStart), used purely as chart context next
 * to a forecast. Returns null if the column is missing.
 */
function dailyHistoryFromCsv(text) {
  var rows = parseCsv(text);
  if (!rows.length) return null;
  var header = (rows[0] || []).map(function (h) {
    return String(h).trim().replace(/^\uFEFF/, '');
  });
  var idx = header.indexOf('DaysSinceStart'), tbf = header.indexOf('TBF');
  if (idx < 0) return null;
  function numeric(cell) {
    if (cell === undefined || !String(cell).trim()) return NaN;
    return Number(cell);
  }
  return dailyHistory(rows.slice(1), function (row) {
    if (tbf >= 0 && !Number.isFinite(numeric(row[tbf]))) return NaN;
    return numeric(row[idx]);
  });
}

function parseProjectJson(text) {
  var project = JSON.parse(text.replace(/^\uFEFF/, ''));
  if (!project || !Array.isArray(project.rows) || !project.rows.length) {
    throw new Error('JSON must contain a non-empty rows array.');
  }
  return project;
}

function dailyHistoryFromJson(project) {
  return dailyHistory(project.rows, function (row) {
    var day = row && row.DaysSinceStart;
    return row && Number.isFinite(row.TBF) ? day : NaN;
  });
}

function dailyHistory(rows, dayOf) {
  var counts = new Map(), totalEvents = 0;
  for (var r = 0; r < rows.length; r++) {
    var v = dayOf(rows[r]);
    if (!Number.isInteger(v) || v < 0 || v > MAX_PROJECT_DAY) continue;
    var day = v;
    counts.set(day, (counts.get(day) || 0) + 1);
    totalEvents++;
  }
  if (!counts.size) return null;
  var keys = Array.from(counts.keys()).sort(function (a, b) { return a - b; });
  var first_day = keys[0], last_day = keys[keys.length - 1];
  var days = [], cum = 0;
  for (var d = first_day; d <= last_day; d++) {
    var c = counts.get(d) || 0;
    cum += c;
    days.push({ day: d, count: c, cum: cum });
  }
  return { first_day: first_day, last_day: last_day, totalEvents: totalEvents, days: days };
}

/* ===================== payload -> chart model (pure) ===================== */

var COMPARISON_SERIES = [
  { id: 'actual', label: 'Observed', color: '#475569', defaultVisible: true },
  { id: 'lstm', label: 'LSTM', color: '#2563eb', defaultVisible: true },
  { id: 'transformer', label: 'Transformer', color: '#ea580c', defaultVisible: true },
  { id: 'equal', label: '50/50 ensemble', color: '#15803d', dash: [6, 3], defaultVisible: true },
  { id: 'zero', label: 'Always zero', color: '#64748b', dash: [3, 3] },
  { id: 'persistence', label: 'Persistence', color: '#0e7490', dash: [3, 3] },
  { id: 'meanRate', label: 'Mean-rate', color: '#a16207', dash: [3, 3] },
  { id: 'custom', label: 'Custom ensemble', color: '#7c3aed', defaultVisible: true }
];

function blendPredictions(lstm, transformer, percentLstm) {
  var w = percentLstm / 100;
  return lstm.map(function (v, i) { return w * v + (1 - w) * transformer[i]; });
}

function comparisonMetrics(actual, predicted) {
  var absolute = 0, squared = 0, actualTotal = 0, predictedTotal = 0;
  for (var i = 0; i < actual.length; i++) {
    var error = predicted[i] - actual[i];
    absolute += Math.abs(error);
    squared += error * error;
    actualTotal += actual[i];
    predictedTotal += predicted[i];
  }
  return {
    mae: absolute / actual.length,
    rmse: Math.sqrt(squared / actual.length),
    actualTotal: actualTotal,
    predictedTotal: predictedTotal,
    totalError: predictedTotal - actualTotal
  };
}

function buildComparison(lstm, transformer, history) {
  var left = lstm.days, right = transformer.days;
  if (lstm.project.project_id !== transformer.project.project_id
      || lstm.protocol !== transformer.protocol
      || lstm.model.feature_set !== transformer.model.feature_set
      || !Array.isArray(left) || !Array.isArray(right) || !left.length
      || left.length !== right.length) {
    throw new Error('The API responses do not describe the same project and evaluation window.');
  }

  var warmup = lstm.warmup, otherWarmup = transformer.warmup;
  var first = left[0].day;
  if (!warmup || !otherWarmup || warmup.first_day !== otherWarmup.first_day
      || warmup.last_day !== otherWarmup.last_day || warmup.last_day !== first - 1
      || !Number.isFinite(warmup.mean_daily_failures) || warmup.mean_daily_failures < 0
      || warmup.mean_daily_failures !== otherWarmup.mean_daily_failures) {
    throw new Error('The models did not use the same warm-up window.');
  }
  function observedDay(day) {
    var row = history && history.days[day - history.first_day];
    return row && row.day === day ? row.count : null;
  }
  var previousDay = observedDay(first - 1);
  if (!Number.isInteger(previousDay) || previousDay < 0) {
    throw new Error('Could not find the observed day before evaluation for the persistence baseline.');
  }

  var days = [], actual = [], lstmValues = [], transformerValues = [];
  var lstmRaw = [], transformerRaw = [];
  for (var i = 0; i < left.length; i++) {
    var a = left[i], b = right[i];
    if (!Number.isInteger(a.day) || a.day !== first + i || b.day !== a.day
        || !Number.isInteger(a.target) || a.target < 0 || b.target !== a.target
        || observedDay(a.day) !== a.target
        || !Number.isFinite(a.prediction) || a.prediction < 0
        || !Number.isFinite(b.prediction) || b.prediction < 0) {
      throw new Error('Held-out days, observed counts, or predictions do not match the comparison contract.');
    }
    days.push(a.day);
    actual.push(a.target);
    lstmValues.push(a.prediction);
    transformerValues.push(b.prediction);
    lstmRaw.push(Number.isFinite(a.raw_prediction) ? a.raw_prediction : null);
    transformerRaw.push(Number.isFinite(b.raw_prediction) ? b.raw_prediction : null);
  }
  var predictions = {
    lstm: lstmValues,
    transformer: transformerValues,
    equal: blendPredictions(lstmValues, transformerValues, 50),
    zero: actual.map(function () { return 0; }),
    persistence: [previousDay].concat(actual.slice(0, -1)),
    meanRate: actual.map(function () { return warmup.mean_daily_failures; })
  };
  var metrics = {};
  Object.keys(predictions).forEach(function (name) {
    metrics[name] = comparisonMetrics(actual, predictions[name]);
  });
  return Object.assign({
    projectId: lstm.project.project_id, protocol: lstm.protocol,
    lstmId: lstm.model.model_id, transformerId: transformer.model.model_id,
    historyStart: history.first_day, warmupStart: warmup.first_day, warmupEnd: warmup.last_day,
    days: days, actual: actual, predictions: predictions, metrics: metrics,
    lstmRaw: lstmRaw, transformerRaw: transformerRaw
  }, weightCurve(actual, lstmValues, transformerValues));
}

function weightCurve(actual, lstmValues, transformerValues) {
  var weights = [], maeByWeight = [];
  for (var weight = 0; weight <= 100; weight++) {
    var error = 0, w = weight / 100;
    for (var j = 0; j < actual.length; j++) {
      error += Math.abs(w * lstmValues[j] + (1 - w) * transformerValues[j] - actual[j]);
    }
    weights.push(weight);
    maeByWeight.push(error / actual.length);
  }
  return { weights: weights, maeByWeight: maeByWeight };
}

function evaluationSegments(comparison) {
  var segments = [
    { label: 'Earlier history', first: comparison.historyStart, last: comparison.warmupStart - 1 },
    { label: 'Warm-up', first: comparison.warmupStart, last: comparison.warmupEnd },
    { label: 'Held-out evaluation', first: comparison.days[0], last: comparison.days.at(-1) }
  ];
  return segments.filter(function (segment) { return segment.last >= segment.first; });
}

function selectComparisonRange(comparison, first, last) {
  var lower = comparison.days[0], upper = comparison.days.at(-1);
  if (!Number.isInteger(first) || !Number.isInteger(last)
      || first < lower || last > upper || last < first) {
    throw new Error('Enter a start and end within held-out days ' + lower + '–' + upper + '.');
  }
  if (last - first + 1 > MAX_COMPARE_RANGE_DAYS) {
    throw new Error('Select at most ' + MAX_COMPARE_RANGE_DAYS + ' days, including both endpoints.');
  }

  var start = first - lower, stop = last - lower + 1;
  var actual = comparison.actual.slice(start, stop), predictions = {}, metrics = {};
  Object.keys(comparison.predictions).forEach(function (name) {
    predictions[name] = comparison.predictions[name].slice(start, stop);
    metrics[name] = comparisonMetrics(actual, predictions[name]);
  });
  return Object.assign({
    days: comparison.days.slice(start, stop), actual: actual, predictions: predictions, metrics: metrics,
    lstmRaw: comparison.lstmRaw.slice(start, stop),
    transformerRaw: comparison.transformerRaw.slice(start, stop)
  }, weightCurve(actual, predictions.lstm, predictions.transformer));
}

function analyzeErrors(view, custom) {
  var groups = { zero: 0, reporting: 0 };
  view.actual.forEach(function (count) { groups[count === 0 ? 'zero' : 'reporting']++; });
  var p = view.predictions;
  var breakdown = COMPARISON_SERIES.slice(1).map(function (spec) {
    var values = spec.id === 'custom' ? custom : p[spec.id];
    var zero = 0, reporting = 0;
    view.actual.forEach(function (count, i) {
      var error = Math.abs(values[i] - count);
      if (count === 0) zero += error;
      else reporting += error;
    });
    return [spec.label, groups.zero ? zero / groups.zero : null,
      groups.reporting ? reporting / groups.reporting : null];
  });

  var same = 0, opposite = 0, exact = 0, better = 0, between = 0, tied = 0;
  var tolerance = 1e-9;
  view.actual.forEach(function (count, i) {
    var left = p.lstm[i] - count, right = p.transformer[i] - count;
    if (Math.abs(left) <= tolerance || Math.abs(right) <= tolerance) exact++;
    else if (Math.sign(left) === Math.sign(right)) same++;
    else opposite++;

    var error = Math.abs(custom[i] - count);
    var best = Math.min(Math.abs(left), Math.abs(right));
    var worst = Math.max(Math.abs(left), Math.abs(right));
    if (error < best - tolerance) better++;
    else if (Math.abs(error - best) <= tolerance || Math.abs(error - worst) <= tolerance) tied++;
    else between++;
  });

  return { groups: groups, breakdown: breakdown,
    same: same, opposite: opposite, exact: exact, better: better, between: between, tied: tied };
}

function largestMisses(view) {
  return view.days.map(function (day, i) {
    var actual = view.actual[i], lstm = view.predictions.lstm[i], transformer = view.predictions.transformer[i];
    return { day: day, actual: actual, lstm: lstm, transformer: transformer,
      error: Math.max(Math.abs(lstm - actual), Math.abs(transformer - actual)) };
  }).filter(function (row) { return row.error > 0; })
    .sort(function (left, right) { return right.error - left.error || left.day - right.day; })
    .slice(0, 5);
}

function buildErrorChart(view, custom, focusDay) {
  return {
    signed: true, focusDay: focusDay,
    xLabel: 'Project day', yLabel: 'Predicted − observed',
    series: ['lstm', 'transformer', 'custom'].map(function (id) {
      var spec = COMPARISON_SERIES.find(function (series) { return series.id === id; });
      var values = id === 'custom' ? custom : view.predictions[id];
      return Object.assign({}, spec, {
        xs: view.days, ys: values.map(function (value, i) { return value - view.actual[i]; }),
        dots: view.days.length === 1
      });
    })
  };
}

function buildComparisonChart(comparison, custom, options) {
  var series = [];
  function add(spec, values) {
    series.push(Object.assign({}, spec, {
      label: spec.id === 'custom' ? spec.label + ' (' + options.weight + '% LSTM)' : spec.label,
      xs: comparison.days, ys: options.cumulative ? cumulative(values) : values,
      step: !options.cumulative, dots: comparison.days.length === 1
    }));
  }
  COMPARISON_SERIES.forEach(function (spec) {
    if (!options.visible.has(spec.id)) return;
    if (spec.id === 'custom' && options.weight === 50 && options.visible.has('equal')) return;
    add(spec, spec.id === 'actual' ? comparison.actual
      : spec.id === 'custom' ? custom : comparison.predictions[spec.id]);
  });
  if (options.showRaw) {
    add({ id: 'lstmRaw', label: 'LSTM raw', color: '#93c5fd', dash: [3, 3] }, comparison.lstmRaw);
    add({ id: 'transformerRaw', label: 'Transformer raw', color: '#fdba74', dash: [3, 3] }, comparison.transformerRaw);
  }
  return {
    series: series, hideLegend: true, focusDay: options.focusDay,
    yLabel: options.cumulative ? 'Reports in shown window' : 'Reports per day'
  };
}

function buildWeightChart(comparison, weight) {
  var curve = comparison.maeByWeight;
  return {
    xLabel: 'LSTM share (%)', xHoverLabel: 'LSTM weight', xSuffix: '%',
    yLabel: 'MAE (reports/day)',
    series: [
      { label: 'MAE', xs: comparison.weights, ys: curve, color: '#64748b' },
      { label: '50/50', xs: [50], ys: [curve[50]], color: '#15803d', dots: true },
      { label: 'Selected', xs: [weight], ys: [curve[weight]], color: '#7c3aed', dots: true }
    ]
  };
}

function buildForecastModel(payload, history, opts) {
  var o = opts || {};
  var fdays = Array.isArray(payload.days) ? payload.days : [];
  var fxs = fdays.map(function (d) { return d.day; });
  var fys = fdays.map(function (d) { return d.prediction; });
  var rys = fdays.map(function (d) { return d.raw_prediction; });
  var hxs = [], hys = [];
  var project = payload.project;
  var origin = project.last_day, observed = project.n_events_used;
  var historyMatches = history && history.days.length
    && history.first_day === project.first_day && history.last_day === origin
    && history.totalEvents === observed;
  if (historyMatches) {
    var src = o.cumulative ? history.days : history.days.slice(-HISTORY_TAIL_DAYS);
    hxs = src.map(function (d) { return d.day; });
    hys = src.map(function (d) { return o.cumulative ? d.cum : d.count; });
  }
  if (o.cumulative) {
    var s1 = 0, s2 = 0;
    fxs.unshift(origin);
    fys = [observed].concat(fys.map(function (v) { return observed + (s1 += v); }));
    rys = [observed].concat(rys.map(function (v) { return observed + (s2 += v); }));
  }
  var series = [];
  if (hxs.length) {
    series.push({ id: 'history', label: o.cumulative ? 'Actual (cum.)' : 'Actual (history)', xs: hxs, ys: hys, color: '#64748b', step: !o.cumulative, width: 1.75 });
  }
  series.push({ id: 'forecast', label: o.cumulative ? 'Predicted (cum.)' : 'Predicted', xs: fxs, ys: fys, color: '#f97316', dots: true, width: 2 });
  if (o.showRaw) {
    series.push({ id: 'raw', label: 'Raw (uncalibrated)', xs: fxs, ys: rys, color: '#94a3b8', dash: [5, 4], width: 1.5 });
  }
  var bands = [];
  if (fdays.length) {
    bands.push({ from: fdays[0].day - 0.5, to: fdays.at(-1).day + 0.5, label: 'forecast horizon', color: 'rgba(249,115,22,0.07)' });
  }
  var sm = payload.summary || {};
  var title = (payload.project ? payload.project.project_id + ' \u00b7 ' : '') +
    (payload.model ? payload.model.model_id + ' \u00b7 ' : '') +
    (payload.protocol || '') +
    (sm.total_predicted_failures !== undefined ? ' \u00b7 total ' + fmt(sm.total_predicted_failures) : '');
  return { series: series, bands: bands, historyMatches: Boolean(historyMatches), yLabel: o.cumulative ? 'cumulative failures' : 'failures / day', title: title };
}

/* ============================ chart renderer ============================ */

function niceTicks(min, max, targetCount) {
  if (!Number.isFinite(min) || !Number.isFinite(max) || max <= min) return [min];
  var span = max - min;
  var step0 = span / Math.max(1, targetCount);
  var mag = Math.pow(10, Math.floor(Math.log10(step0)));
  var norm = step0 / mag;
  var step;
  if (norm <= 1) step = 1; else if (norm <= 2) step = 2; else if (norm <= 5) step = 5; else step = 10;
  step *= mag;
  if (!Number.isFinite(step) || step <= 0) return [min, max];
  var first = Math.ceil(min / step);
  var last = Math.floor(max / step + 1e-9);
  var ticks = [];
  for (var i = 0; i <= last - first; i++) ticks.push((first + i) * step || 0);
  return ticks;
}

function integerTicks(min, max, targetCount) {
  var first = Math.ceil(min), last = Math.floor(max);
  if (last < first) return [];
  if (last - first <= targetCount) {
    return Array.from({ length: last - first + 1 }, function (_, index) {
      return first + index;
    });
  }
  return niceTicks(first, last, targetCount);
}

function tickLabel(value) {
  return String(Number(value.toPrecision(6)));
}

function drawLegendItem(ctx, series, x, y) {
  ctx.strokeStyle = series.color;
  ctx.lineWidth = 2;
  ctx.setLineDash(series.dash || []);
  ctx.beginPath();
  ctx.moveTo(x, y);
  ctx.lineTo(x + 14, y);
  ctx.stroke();
  ctx.setLineDash([]);
  ctx.fillStyle = '#334155';
  ctx.textAlign = 'left';
  ctx.textBaseline = 'middle';
  ctx.fillText(series.label, x + 18, y);
}

function drawChart(canvas, model) {
  if (!canvas || !model) return;
  var dpr = window.devicePixelRatio || 1;
  var w = Math.max(80, canvas.clientWidth || 640);
  var h = Math.max(60, canvas.clientHeight || 340);
  canvas.width = Math.round(w * dpr);
  canvas.height = Math.round(h * dpr);
  var ctx = canvas.getContext('2d');
  ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
  ctx.clearRect(0, 0, w, h);
  var M = { l: 62, r: 16, t: 34, b: 40 };

  var xmin = Infinity, xmax = -Infinity, ymin = 0, ymax = 0, hasData = false, i, j, s;
  for (i = 0; i < model.series.length; i++) {
    s = model.series[i];
    for (j = 0; j < s.xs.length; j++) {
      var xv = s.xs[j], yv = s.ys[j];
      if (!Number.isFinite(xv) || yv === null || yv === undefined || !Number.isFinite(yv)) continue;
      hasData = true;
      if (xv < xmin) xmin = xv;
      if (xv > xmax) xmax = xv;
      if (model.signed && yv < ymin) ymin = yv;
      if (yv > ymax) ymax = yv;
    }
  }
  var bands = model.bands || [];
  for (i = 0; i < bands.length; i++) {
    if (Number.isFinite(bands[i].from) && bands[i].from < xmin) xmin = bands[i].from;
    if (Number.isFinite(bands[i].to) && bands[i].to > xmax) xmax = bands[i].to;
  }
  if (!hasData) {
    ctx.fillStyle = '#94a3b8';
    ctx.font = '13px system-ui, sans-serif';
    ctx.textAlign = 'center';
    ctx.fillText('no data', w / 2, h / 2);
    canvas.__chart = null;
    return;
  }
  var xticks = integerTicks(xmin, xmax, 7);
  if (xmax <= xmin) xmax = xmin + 1;
  if (model.signed) {
    ymax = (Math.max(-ymin, ymax) || 1) * 1.1;
    ymin = -ymax;
  } else {
    ymax = (ymax || 1) * 1.1;
  }

  var X = function (v) { return M.l + (v - xmin) / (xmax - xmin) * (w - M.l - M.r); };
  var Y = function (v) { return (h - M.b) - ((v - ymin) / (ymax - ymin)) * (h - M.t - M.b); };

  ctx.font = '11px system-ui, sans-serif';

  /* title */
  if (model.title) {
    ctx.fillStyle = '#0f172a';
    ctx.font = '600 12px system-ui, sans-serif';
    ctx.textAlign = 'left';
    ctx.textBaseline = 'alphabetic';
    ctx.fillText(model.title, M.l, 16);
    ctx.font = '11px system-ui, sans-serif';
  }

  /* y grid + labels */
  var yticks = niceTicks(ymin, ymax, 5), k;
  for (k = 0; k < yticks.length; k++) {
    var py = Y(yticks[k]);
    ctx.strokeStyle = model.signed && yticks[k] === 0 ? '#94a3b8' : '#e2e8f0';
    ctx.lineWidth = 1;
    ctx.beginPath(); ctx.moveTo(M.l, py); ctx.lineTo(w - M.r, py); ctx.stroke();
    ctx.fillStyle = '#64748b';
    ctx.textAlign = 'right';
    ctx.textBaseline = 'middle';
    ctx.fillText(tickLabel(yticks[k]), M.l - 8, py);
  }

  /* x grid + labels */
  ctx.textAlign = 'center';
  ctx.textBaseline = 'top';
  for (k = 0; k < xticks.length; k++) {
    var px = X(xticks[k]);
    ctx.strokeStyle = '#eef2f7';
    ctx.beginPath(); ctx.moveTo(px, M.t); ctx.lineTo(px, h - M.b); ctx.stroke();
    ctx.fillStyle = '#64748b';
    ctx.fillText(String(xticks[k]) + (model.xSuffix || ''), px, h - M.b + 8);
  }

  if (model.xLabel) {
    ctx.fillStyle = '#475569';
    ctx.fillText(model.xLabel, (M.l + w - M.r) / 2, h - 15);
  }

  /* y axis label */
  if (model.yLabel) {
    ctx.save();
    ctx.translate(14, (M.t + h - M.b) / 2);
    ctx.rotate(-Math.PI / 2);
    ctx.textAlign = 'center';
    ctx.textBaseline = 'middle';
    ctx.fillStyle = '#475569';
    ctx.fillText(model.yLabel, 0, 0);
    ctx.restore();
  }

  /* bands (background) */
  for (i = 0; i < bands.length; i++) {
    var x1 = X(Math.max(bands[i].from, xmin)), x2 = X(Math.min(bands[i].to, xmax));
    ctx.fillStyle = bands[i].color || 'rgba(249,115,22,0.07)';
    ctx.fillRect(x1, M.t, x2 - x1, h - M.b - M.t);
    if (bands[i].label) {
      ctx.fillStyle = '#b45309';
      ctx.textAlign = 'left';
      ctx.textBaseline = 'top';
      ctx.fillText(bands[i].label, x1 + 6, M.t + 4);
    }
  }

  if (Number.isInteger(model.focusDay) && model.focusDay >= xmin && model.focusDay <= xmax) {
    var focusX = X(model.focusDay);
    ctx.strokeStyle = '#64748b';
    ctx.setLineDash([4, 4]);
    ctx.beginPath(); ctx.moveTo(focusX, M.t); ctx.lineTo(focusX, h - M.b); ctx.stroke();
    ctx.setLineDash([]);
  }

  /* series */
  for (i = 0; i < model.series.length; i++) {
    s = model.series[i];
    ctx.strokeStyle = s.color;
    ctx.lineWidth = s.width || 2;
    ctx.setLineDash(s.dash || []);
    ctx.beginPath();
    var started = false, prevY = null;
    for (j = 0; j < s.xs.length; j++) {
      var xv2 = s.xs[j], yv2 = s.ys[j];
      if (yv2 === null || yv2 === undefined || !Number.isFinite(yv2)) { started = false; continue; }
      var cx = X(xv2), cy = Y(model.signed ? yv2 : Math.max(0, yv2));
      if (!started) { ctx.moveTo(cx, cy); started = true; }
      else if (s.step) { ctx.lineTo(cx, prevY); ctx.lineTo(cx, cy); }
      else ctx.lineTo(cx, cy);
      prevY = cy;
    }
    ctx.stroke();
    ctx.setLineDash([]);
    if (s.dots) {
      ctx.fillStyle = s.color;
      for (j = 0; j < s.xs.length; j++) {
        var yv3 = s.ys[j];
        if (yv3 === null || yv3 === undefined || !Number.isFinite(yv3)) continue;
        ctx.beginPath();
        ctx.arc(X(s.xs[j]), Y(yv3), 2.6, 0, Math.PI * 2);
        ctx.fill();
      }
    }
  }

  /* legend (top-right) */
  if (!model.hideLegend) {
    var widths = model.series.map(function (series) { return ctx.measureText(series.label).width + 26; });
    var lx = w - M.r - widths.reduce(function (total, width) { return total + width; }, 8);
    model.series.forEach(function (series, index) {
      drawLegendItem(ctx, series, lx + 4, 14);
      lx += widths[index];
    });
  }

  canvas.__chart = { model: model, xmin: xmin, xmax: xmax, M: M, w: w, h: h, X: X, Y: Y };
}

function seriesValueAt(s, x) {
  var index = s.xs.indexOf(x);
  return index < 0 ? null : s.ys[index];
}

function attachHoverOnce(canvasId, tipId) {
  var canvas = el(canvasId), tip = el(tipId);
  if (!canvas || !tip || canvas.__hoverWired) return;
  canvas.__hoverWired = true;
  canvas.addEventListener('mousemove', function (ev) {
    var st = canvas.__chart;
    if (!st || !st.model) { tip.style.display = 'none'; return; }
    var rect = canvas.getBoundingClientRect();
    var mx = ev.clientX - rect.left;
    if (mx < st.M.l || mx > st.w - st.M.r) { tip.style.display = 'none'; return; }
    var xval = st.xmin + (mx - st.M.l) / (st.w - st.M.l - st.M.r) * (st.xmax - st.xmin);
    var best = null, i, s;
    for (i = 0; i < st.model.series.length; i++) {
      s = st.model.series[i];
      for (var j = 0; j < s.xs.length; j++) {
        var d = Math.abs(s.xs[j] - xval);
        if (!best || d < best.d) best = { d: d, x: s.xs[j] };
      }
    }
    if (!best) { tip.style.display = 'none'; return; }
    drawChart(canvas, st.model);
    var st2 = canvas.__chart;
    var px = st2.X(best.x);
    var ctx = canvas.getContext('2d');
    ctx.save();
    ctx.strokeStyle = 'rgba(15,23,42,0.28)';
    ctx.setLineDash([4, 4]);
    ctx.beginPath();
    ctx.moveTo(px, st2.M.t);
    ctx.lineTo(px, st2.h - st2.M.b);
    ctx.stroke();
    ctx.setLineDash([]);
    for (i = 0; i < st2.model.series.length; i++) {
      s = st2.model.series[i];
      var v = seriesValueAt(s, best.x);
      if (v === null || v === undefined || !Number.isFinite(v)) continue;
      ctx.fillStyle = s.color;
      ctx.beginPath();
      ctx.arc(px, st2.Y(v), 3.2, 0, Math.PI * 2);
      ctx.fill();
    }
    ctx.restore();
    var html = '<b>' + esc(st2.model.xHoverLabel || 'Day') + ' ' + best.x + (st2.model.xSuffix || '') + '</b>';
    for (i = 0; i < st2.model.series.length; i++) {
      s = st2.model.series[i];
      var v2 = seriesValueAt(s, best.x);
      if (v2 === null || v2 === undefined) continue;
      html += '<div><span class="sw" style="background:' + s.color + '"></span>' + esc(s.label) + ': ' + fmt(v2) + '</div>';
    }
    tip.innerHTML = html;
    tip.style.display = 'block';
    var tw = tip.offsetWidth, th = tip.offsetHeight;
    var lx = px + 14, ly2 = (ev.clientY - rect.top) - th - 8;
    if (lx + tw > st2.w - 6) lx = px - tw - 14;
    if (lx < 4) lx = 4;
    if (ly2 < 4) ly2 = 4;
    tip.style.left = lx + 'px';
    tip.style.top = ly2 + 'px';
  });
  canvas.addEventListener('mouseleave', function () {
    tip.style.display = 'none';
    var st = canvas.__chart;
    if (st && st.model) drawChart(canvas, st.model);
  });
}

function exportPng(canvas, filename) {
  if (!canvas || !canvas.width) return;
  var out = document.createElement('canvas');
  var ctx = out.getContext('2d');
  var chart = canvas.__chart;
  var legend = chart && chart.model.hideLegend ? chart.model.series : [];
  var scale = chart ? canvas.width / chart.w : 1;
  var padding = 12, rowHeight = 20;
  var x = padding, row = 0, width = canvas.width / scale;
  ctx.font = '11px system-ui, sans-serif';
  var items = legend.map(function (series) {
    var itemWidth = ctx.measureText(series.label).width + 30;
    width = Math.max(width, padding * 2 + itemWidth);
    if (x + itemWidth > width - padding) {
      x = padding;
      row++;
    }
    var item = { series: series, x: x, y: padding + (row + 0.5) * rowHeight };
    x += itemWidth;
    return item;
  });
  out.width = Math.ceil(width * scale);
  out.height = canvas.height + (items.length ? Math.ceil((2 * padding + (row + 1) * rowHeight) * scale) : 0);
  ctx.fillStyle = '#ffffff';
  ctx.fillRect(0, 0, out.width, out.height);
  ctx.drawImage(canvas, 0, 0);
  if (items.length) {
    ctx.setTransform(scale, 0, 0, scale, 0, canvas.height);
    ctx.font = '11px system-ui, sans-serif';
    items.forEach(function (item) { drawLegendItem(ctx, item.series, item.x, item.y); });
  }
  var a = document.createElement('a');
  a.href = out.toDataURL('image/png');
  a.download = filename || 'chart.png';
  document.body.appendChild(a);
  a.click();
  a.remove();
}

/* ============================ app state / DOM ============================ */

function timerText(label, seconds) {
  return label + '\u2026 ' + seconds.toFixed(1) + ' s';
}

var COMPARISON_MODELS = ['universal_lstm_anchored', 'universal_transformer_anchored'];
var state = { models: [], file: null, history: null, comparison: null, view: null, focusDay: null, fcPayload: null };
var busy = false;

function setStatus(msg, kind) {
  var s = el('status');
  if (!s) return;
  s.textContent = msg;
  s.className = 'status ' + (kind || 'info');
}

function setHealth(okFlag) {
  var h = el('health');
  if (!h) return;
  h.textContent = okFlag ? '\u25cf online' : '\u25cf offline';
  h.className = 'pill ' + (okFlag ? 'good' : 'bad');
}

function startTimer(msgFn) {
  var t0 = performance.now();
  var iv = setInterval(function () {
    setStatus(msgFn((performance.now() - t0) / 1000), 'info');
  }, 250);
  return function () {
    clearInterval(iv);
    return (performance.now() - t0) / 1000;
  };
}

function comparisonModelsAvailable() {
  return COMPARISON_MODELS.every(function (id) {
    return state.models.some(function (model) {
      return model.model_id === id && model.supported_tasks.indexOf('evaluate') >= 0;
    });
  });
}

function setBusy(b) {
  busy = b;
  el('btn-compare').disabled = b || !state.history || !comparisonModelsAvailable();
  el('btn-forecast').disabled = b || !state.file || !state.models.length;
  el('file').disabled = b;
  el('model').disabled = b;
  el('horizon').disabled = b;
}

function setActiveTab(name) {
  ['compare', 'forecast'].forEach(function (id) {
    var tab = el('tab-' + id);
    var active = name === id;
    tab.setAttribute('aria-selected', String(active));
    tab.tabIndex = active ? 0 : -1;
    el(id + '-panel').hidden = !active;
  });
  el('btn-compare').hidden = name !== 'compare';
  el('forecast-controls').hidden = name !== 'forecast';
  if (name === 'compare') renderComparison();
  else renderForecast();
}

function wireTabs() {
  ['compare', 'forecast'].forEach(function (name) {
    var tab = el('tab-' + name);
    tab.addEventListener('click', function () { setActiveTab(name); });
    tab.addEventListener('keydown', function (e) {
      var target;
      if (e.key === 'Home') target = 'compare';
      else if (e.key === 'End') target = 'forecast';
      else if (e.key === 'ArrowLeft' || e.key === 'ArrowRight') {
        target = name === 'compare' ? 'forecast' : 'compare';
      } else return;
      e.preventDefault();
      setActiveTab(target);
      el('tab-' + target).focus();
    });
  });
}

async function loadModels() {
  var sel = el('model');
  try {
    var res = await fetch('/api/v1/models');
    if (!res.ok) throw new Error('HTTP ' + res.status);
    var j = await res.json();
    state.models = j.models || [];
    sel.innerHTML = '';
    for (var i = 0; i < state.models.length; i++) {
      var m = state.models[i];
      var o = document.createElement('option');
      o.value = m.model_id;
      o.textContent = m.model_id + ' \u00b7 ' + (m.protocol || '');
      if (m.is_default) o.selected = true;
      sel.appendChild(o);
    }
    if (!state.models.length) sel.innerHTML = '<option>no models registered</option>';
  } catch (e) {
    sel.innerHTML = '<option>unavailable</option>';
    setStatus('Could not load model catalog: ' + e.message, 'error');
  } finally {
    setBusy(busy);
  }
}

function isJsonFile(file) {
  return /\.json$/i.test(file.name) || file.type === 'application/json';
}

function pickFile(file) {
  if (busy) return;
  state.file = file || null;
  state.history = null;
  clearComparison();
  clearForecast();
  setBusy(false);
  setStatus('Choose Compare to evaluate both models, or open Forecast.', 'info');
  var title = el('drop-title'), meta = el('file-meta');
  if (!file) { title.textContent = 'Drop a CSV or JSON file here'; meta.textContent = ''; return; }
  title.textContent = file.name;
  meta.textContent = 'reading\u2026';
  var reader = new FileReader();
  reader.onload = function () {
    if (state.file !== file) return;
    var input = String(reader.result || ''), h;
    try {
      h = isJsonFile(file) ? dailyHistoryFromJson(parseProjectJson(input)) : dailyHistoryFromCsv(input);
    } catch (e) {
      meta.textContent = 'Could not read JSON: ' + e.message;
      return;
    }
    state.history = h;
    setBusy(busy);
    if (h) {
      meta.textContent = h.days.length + ' days (day ' + h.first_day + '\u2013' + h.last_day + ') \u00b7 ' + h.totalEvents + ' events parsed';
    } else {
      meta.textContent = 'Loaded (no history preview)';
    }
  };
  reader.onerror = function () {
    if (state.file === file) meta.textContent = 'Could not read file';
  };
  reader.readAsText(file);
}

function wireFileInput() {
  var input = el('file'), drop = el('drop');
  input.addEventListener('change', function () {
    pickFile(input.files && input.files[0]);
  });
  ['dragenter', 'dragover'].forEach(function (ev) {
    drop.addEventListener(ev, function (e) { e.preventDefault(); drop.classList.add('over'); });
  });
  ['dragleave', 'drop'].forEach(function (ev) {
    drop.addEventListener(ev, function (e) { e.preventDefault(); drop.classList.remove('over'); });
  });
  drop.addEventListener('drop', function (e) {
    var f = e.dataTransfer && e.dataTransfer.files && e.dataTransfer.files[0];
    if (f) pickFile(f);
  });
}

async function postProject(task, file, params) {
  var path = '/api/v1/' + task;
  var options = { method: 'POST' };
  if (isJsonFile(file)) {
    var project = parseProjectJson(await file.text());
    // Task controls come from the form, including when a forecast request is uploaded for evaluation.
    delete project.horizon;
    Object.keys(params).forEach(function (key) { project[key] = params[key]; });
    options.headers = { 'Content-Type': 'application/json' };
    options.body = JSON.stringify(project);
    path += '/json';
  } else {
    var fd = new FormData();
    fd.append('file', file, file.name);
    Object.keys(params).forEach(function (key) { fd.append(key, String(params[key])); });
    options.body = fd;
    path += '/csv';
  }
  var res = await fetch(path, options);
  var text = await res.text();
  var json = null;
  try { json = JSON.parse(text); } catch { /* non-JSON body */ }
  if (!res.ok) {
    var detail = json && json.detail
      ? (typeof json.detail === 'string' ? json.detail : JSON.stringify(json.detail))
      : (text.slice(0, 300) || ('HTTP ' + res.status));
    throw new Error(detail);
  }
  if (!json) throw new Error('unexpected non-JSON response');
  return json;
}

function setChips(id, pairs) {
  var box = el(id);
  if (!box) return;
  box.innerHTML = '';
  pairs.forEach(function (pair) {
    var c = document.createElement('div');
    c.className = 'chip';
    var l = document.createElement('span'); l.className = 'chip-l'; l.textContent = pair[0];
    var v = document.createElement('span'); v.className = 'chip-v'; v.textContent = pair[1];
    c.appendChild(l); c.appendChild(v);
    box.appendChild(c);
  });
}

function buildTable(id, columns, rows) {
  var t = el(id);
  if (!t) return;
  var html = '<thead><tr>' + columns.map(function (c) { return '<th>' + esc(c) + '</th>'; }).join('') + '</tr></thead><tbody>';
  rows.forEach(function (r) {
    html += '<tr>' + r.map(function (v) {
      return '<td>' + (typeof v === 'number' ? fmt(v) : esc(v)) + '</td>';
    }).join('') + '</tr>';
  });
  t.innerHTML = html + '</tbody>';
}

function clearComparison() {
  state.comparison = null;
  state.view = null;
  state.focusDay = null;
  el('error-tip').style.display = 'none';
  el('error-chart').__chart = null;
  el('compare-results').hidden = true;
  el('compare-empty').hidden = false;
  el('compare-meta').textContent = '';
  el('compare-tip').style.display = 'none';
  el('weight-tip').style.display = 'none';
  el('compare-chart').__chart = null;
  el('weight-chart').__chart = null;
}

function wireComparisonControls() {
  var container = el('compare-series');
  COMPARISON_SERIES.forEach(function (spec) {
    var label = document.createElement('label');
    var input = document.createElement('input');
    input.type = 'checkbox';
    input.value = spec.id;
    input.checked = !!spec.defaultVisible;
    input.onchange = renderComparison;
    var swatch = document.createElement('span');
    swatch.className = 'series-key';
    swatch.style.backgroundColor = spec.color;
    label.append(input, swatch, document.createTextNode(spec.label));
    container.appendChild(label);
  });
  el('blend-weight').oninput = function () { renderComparison(false); };
  el('blend-weight').onchange = renderComparison;
  el('compare-cum').onchange = renderComparison;
  el('compare-raw').onchange = renderComparison;
  el('compare-table-details').ontoggle = function () {
    if (this.open) renderComparison();
  };
  el('compare-range').onchange = function () {
    var mode = this.value, comparison = state.comparison;
    el('compare-custom-range').hidden = mode !== 'custom';
    el('compare-range-error').textContent = '';
    if (mode === 'custom') return;
    var last = comparison.days.at(-1);
    var view = mode === 'full' ? comparison : selectComparisonRange(comparison, last - Number(mode) + 1, last);
    showComparisonRange(view);
  };
  el('compare-custom-range').onsubmit = function (event) {
    event.preventDefault();
    var range;
    try {
      range = selectComparisonRange(state.comparison, el('compare-from').valueAsNumber, el('compare-to').valueAsNumber);
    } catch (error) {
      el('compare-range-error').textContent = error.message;
      return;
    }
    showComparisonRange(range);
  };
  el('compare-misses').onclick = function (event) {
    var button = event.target.closest('button[data-day]');
    if (!button) return;
    var day = Number(button.dataset.day);
    var first = Math.max(state.comparison.days[0], day - 7);
    el('compare-range').value = 'custom';
    el('compare-custom-range').hidden = false;
    el('compare-from').value = first;
    el('compare-to').value = day;
    showComparisonRange(selectComparisonRange(state.comparison, first, day), day);
    el('compare-window-summary').focus();
  };
}

function showComparisonRange(view, focusDay) {
  state.view = view;
  state.focusDay = focusDay ?? null;
  el('compare-range-error').textContent = '';
  el('compare-count').textContent = String(view.days.length);
  el('compare-window-summary').textContent = (view === state.comparison ? 'Full evaluation' : 'Selected window')
    + ' · days ' + view.days[0] + '–' + view.days.at(-1) + ' · ' + view.days.length + (view.days.length === 1 ? ' day' : ' days')
    + (state.focusDay === null ? '' : ' · inspecting day ' + state.focusDay);
  renderComparison();
}

function setupComparisonRanges(comparison) {
  var first = comparison.days[0], last = comparison.days.at(-1);
  el('compare-range').value = 'full';
  Array.from(el('compare-range').options).forEach(function (option) {
    var count = Number(option.value);
    if (Number.isInteger(count)) option.disabled = count > comparison.days.length;
  });
  el('compare-custom-range').hidden = true;
  el('compare-from').min = el('compare-to').min = first;
  el('compare-from').max = el('compare-to').max = last;
  el('compare-from').value = Math.max(first, last - MAX_COMPARE_RANGE_DAYS + 1);
  el('compare-to').value = last;

  var timeline = el('compare-timeline');
  timeline.replaceChildren();
  evaluationSegments(comparison).forEach(function (segment) {
    var item = document.createElement('li');
    var title = document.createElement('strong');
    title.textContent = segment.label;
    item.append(title, 'Days ' + segment.first + '–' + segment.last);
    timeline.appendChild(item);
  });
  showComparisonRange(comparison);
}

function comparisonRows(comparison, custom) {
  var p = comparison.predictions;
  return comparison.days.map(function (day, i) {
    return [day, comparison.actual[i], p.lstm[i], p.transformer[i], p.equal[i],
      p.zero[i], p.persistence[i], p.meanRate[i], custom[i]];
  });
}

function renderComparisonMetrics(id, comparison, custom, weight) {
  var customMetrics = comparisonMetrics(comparison.actual, custom);
  buildTable(id, ['Model', 'MAE', 'RMSE', 'Predicted total', 'Total error'], COMPARISON_SERIES.slice(1)
    .map(function (spec) {
      var m = spec.id === 'custom' ? customMetrics : comparison.metrics[spec.id];
      var label = spec.id === 'custom' ? 'Custom (' + weight + '% LSTM)' : spec.label;
      return [label, m.mae, m.rmse, m.predictedTotal, m.totalError];
    }));
}

function renderLargestMisses(view) {
  var misses = largestMisses(view);
  buildTable('compare-misses', ['Day', 'Observed', 'LSTM', 'Transformer', 'Largest absolute error'],
    misses.map(function (row) {
      return [String(row.day), row.actual, row.lstm, row.transformer, row.error];
    }));
  var table = el('compare-misses');
  Array.from(table.tBodies[0].rows).forEach(function (tr, index) {
    var button = document.createElement('button');
    button.type = 'button';
    button.className = 'day-link';
    button.dataset.day = misses[index].day;
    button.textContent = 'Day ' + misses[index].day;
    tr.cells[0].replaceChildren(button);
  });
  table.hidden = !misses.length;
  el('compare-misses-empty').hidden = !!misses.length;
}

function renderComparison(updateTable) {
  var comparison = state.comparison, view = state.view;
  if (!comparison || !view || el('compare-panel').hidden) return;
  var weight = Number(el('blend-weight').value);
  var fullCustom = blendPredictions(comparison.predictions.lstm, comparison.predictions.transformer, weight);
  var isFull = view === comparison;
  var custom = isFull ? fullCustom : blendPredictions(view.predictions.lstm, view.predictions.transformer, weight);
  el('blend-weight-label').textContent = weight + '% LSTM · ' + (100 - weight) + '% Transformer';
  var visible = new Set(Array.from(el('compare-series').querySelectorAll('input:checked'), function (input) {
    return input.value;
  }));
  drawChart(el('compare-chart'), buildComparisonChart(view, custom, {
    weight: weight, cumulative: el('compare-cum').checked,
    showRaw: el('compare-raw').checked, visible: visible, focusDay: state.focusDay
  }));
  drawChart(el('weight-chart'), buildWeightChart(view, weight));
  drawChart(el('error-chart'), buildErrorChart(view, custom, state.focusDay));
  renderComparisonMetrics('compare-metrics', comparison, fullCustom, weight);
  el('compare-window-metrics').hidden = isFull;
  if (!isFull) renderComparisonMetrics('compare-range-metrics', view, custom, weight);

  var analysis = analyzeErrors(view, custom);
  buildTable('compare-error-breakdown', ['Model', 'Zero reports (n=' + analysis.groups.zero + ')',
    'At least one report (n=' + analysis.groups.reporting + ')'], analysis.breakdown.map(function (row) {
    return row.map(function (value) { return value === null ? '—' : value; });
  }));
  setChips('compare-blend-outcomes', [
    ['beats both', analysis.better], ['between the two', analysis.between], ['ties a model', analysis.tied]
  ]);
  setChips('compare-error-directions', [
    ['same direction', analysis.same], ['opposite directions', analysis.opposite],
    ['at least one exact', analysis.exact]
  ]);
  if (updateTable !== false) {
    renderLargestMisses(view);
    if (el('compare-table-details').open) {
      buildTable('compare-table', ['Day', 'Observed', 'LSTM', 'Transformer', '50/50', 'Always zero',
        'Persistence', 'Mean-rate', 'Custom'], comparisonRows(view, custom).map(function (row) {
        row[0] = String(row[0]);
        return row;
      }));
    }
  }
}

function exportComparison() {
  var comparison = state.comparison;
  if (!comparison) return;
  var weight = Number(el('blend-weight').value);
  var custom = blendPredictions(comparison.predictions.lstm, comparison.predictions.transformer, weight);
  var rows = [['day', 'observed', 'lstm', 'transformer', 'ensemble_50_50', 'always_zero',
    'persistence', 'mean_rate', 'custom_ensemble', 'lstm_raw', 'transformer_raw',
    'custom_lstm_percent', 'lstm_model_id', 'transformer_model_id', 'protocol']];
  comparisonRows(comparison, custom).forEach(function (row, i) {
    rows.push(row.concat([comparison.lstmRaw[i] ?? '', comparison.transformerRaw[i] ?? '', weight,
      comparison.lstmId, comparison.transformerId, comparison.protocol]));
  });
  downloadText(comparison.projectId + '_comparison.csv',
    rows.map(function (r) { return r.map(csvEscape).join(','); }).join('\n'), 'text/csv');
}

function clearForecast() {
  state.fcPayload = null;
  el('fc-meta').textContent = '';
  el('fc-count').textContent = '0';
  el('fc-history-note').hidden = true;
  el('fc-tip').style.display = 'none';
  el('fc-png').disabled = true;
  el('fc-csv').disabled = true;
  setChips('fc-chips', []);
  buildTable('fc-table', [], []);
  drawChart(el('fc-chart'), { series: [] });
}

function forecastRows(days) {
  var cumulativeReports = 0;
  return days.map(function (day) {
    cumulativeReports += day.prediction;
    return [day.step, day.day, day.prediction, cumulativeReports];
  });
}

function renderForecast() {
  var p = state.fcPayload;
  if (!p) return;
  var model = buildForecastModel(p, state.history, {
    cumulative: el('fc-cum').checked,
    showRaw: el('fc-raw').checked
  });
  drawChart(el('fc-chart'), model);
  el('fc-history-note').hidden = model.historyMatches;
  attachHoverOnce('fc-chart', 'fc-tip');
  var s = p.summary;
  setChips('fc-chips', [
    ['project', p.project.project_id],
    ['model', p.model.model_id],
    ['protocol', p.protocol],
    ['horizon', String(s.horizon)],
    ['observed reports', String(p.project.n_events_used)],
    ['total predicted', fmt(s.total_predicted_failures)],
    ['mean / day', fmt(s.mean_daily_failures)],
    ['max / day', fmt(s.max_daily_failures)],
    ['active days', String(s.active_days)],
    ['calibration', fmt(p.warmup.calibration)],
    ['\u03b5 threshold', fmt(p.warmup.epsilon)]
  ]);
  el('fc-meta').textContent = p.project.filename || '';
  el('fc-count').textContent = String(p.days.length);
  buildTable('fc-table',
    ['Step', 'Day', 'Predicted reports', 'Cumulative new reports'],
    forecastRows(p.days).map(function ([step, day, prediction, cumulativeReports]) {
      return [String(step), String(day), prediction, cumulativeReports];
    }));
  el('fc-png').disabled = false;
  el('fc-csv').disabled = false;
}

async function runComparison() {
  if (busy || !state.file || !state.history) return;
  if (!comparisonModelsAvailable()) {
    setStatus('Both the anchored LSTM and Transformer are required.', 'error');
    return;
  }
  clearComparison();
  setBusy(true);
  var stage = 'LSTM';
  var stop = startTimer(function (s) { return timerText('Evaluating ' + stage, s); });
  try {
    setStatus('Evaluating LSTM…', 'info');
    var lstm = await postProject('evaluate', state.file, { model_id: COMPARISON_MODELS[0] });
    stage = 'Transformer';
    var transformer = await postProject('evaluate', state.file, { model_id: COMPARISON_MODELS[1] });
    stage = 'comparison';
    var comparison = buildComparison(lstm, transformer, state.history);
    state.comparison = comparison;
    el('blend-weight').value = '50';
    el('compare-meta').textContent = state.file.name;
    el('compare-empty').hidden = true;
    el('compare-results').hidden = false;
    setChips('compare-chips', [
      ['protocol', comparison.protocol],
      ['held-out days', comparison.days[0] + '–' + comparison.days[comparison.days.length - 1]],
      ['observed total', fmt(comparison.metrics.lstm.actualTotal)]
    ]);
    setupComparisonRanges(comparison);
    setStatus('Compared both models on ' + comparison.days.length + ' matched days in '
      + stop().toFixed(1) + ' s.', 'ok');
  } catch (e) {
    stop();
    setStatus(stage + ' failed: ' + e.message, 'error');
  } finally {
    setBusy(false);
  }
}

async function runForecast() {
  if (busy) return;
  if (!state.file) { setStatus('Select a project CSV or JSON file first.', 'error'); return; }
  clearForecast();
  var modelId = el('model').value;
  var m = null;
  state.models.forEach(function (x) { if (x.model_id === modelId) m = x; });
  if (m && Array.isArray(m.supported_tasks) && m.supported_tasks.indexOf('forecast') < 0) {
    setStatus('Model ' + modelId + ' does not support forecasting.', 'error');
    return;
  }
  var horizon = Number(el('horizon').value);
  if (!Number.isInteger(horizon) || horizon < 1 || horizon > 90) {
    setStatus('Horizon must be an integer between 1 and 90.', 'error');
    return;
  }
  setBusy(true);
  var stop = startTimer(function (s) { return timerText('Running forecast', s); });
  try {
    var json = await postProject('forecast', state.file, { horizon: horizon, model_id: modelId });
    var secs = stop();
    state.fcPayload = json;
    renderForecast();
    setStatus('Forecast finished in ' + secs.toFixed(1) + ' s \u00b7 horizon ' + json.summary.horizon +
      ' d \u00b7 total predicted ' + fmt(json.summary.total_predicted_failures) + ' failures.', 'ok');
  } catch (e) {
    stop();
    clearForecast();
    setStatus('Forecast failed: ' + e.message, 'error');
  } finally {
    setBusy(false);
  }
}

function wireResize(canvasId) {
  var canvas = el(canvasId);
  var wrap = canvas && canvas.parentElement;
  if (!wrap) return;
  var redraw = function () {
    var st = canvas.__chart;
    if (canvas.clientWidth > 0 && st && st.model) drawChart(canvas, st.model);
  };
  if (typeof ResizeObserver !== 'undefined') new ResizeObserver(redraw).observe(wrap);
  else window.addEventListener('resize', redraw);
}

async function init() {
  try {
    var r = await fetch('/health');
    setHealth(r.ok);
  } catch { setHealth(false); }
  loadModels();
  wireFileInput();
  wireTabs();
  wireComparisonControls();
  el('btn-compare').addEventListener('click', runComparison);
  el('btn-forecast').addEventListener('click', runForecast);
  el('fc-cum').onchange = renderForecast;
  el('fc-raw').onchange = renderForecast;
  el('compare-png').onclick = function () {
    if (state.comparison) exportPng(el('compare-chart'), state.comparison.projectId + '_comparison.png');
  };
  el('compare-csv').onclick = exportComparison;
  attachHoverOnce('compare-chart', 'compare-tip');
  attachHoverOnce('weight-chart', 'weight-tip');
  attachHoverOnce('error-chart', 'error-tip');
  el('fc-png').onclick = function () {
    if (state.fcPayload) exportPng(el('fc-chart'), state.fcPayload.project.project_id + '_forecast.png');
  };
  el('fc-csv').onclick = function () {
    if (!state.fcPayload) return;
    var rows = [['step', 'day', 'predicted', 'cumulative']].concat(forecastRows(state.fcPayload.days));
    downloadText(state.fcPayload.project.project_id + '_forecast.csv',
      rows.map(function (r) { return r.map(csvEscape).join(','); }).join('\n'), 'text/csv');
  };
  wireResize('compare-chart');
  wireResize('weight-chart');
  wireResize('error-chart');
  wireResize('fc-chart');
  setBusy(false);
  setStatus('Upload a CSV or JSON file to compare the models.', 'info');
}

if (typeof document !== 'undefined') {
  if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', init);
  else init();
} else if (typeof module !== 'undefined' && module.exports) {
  /* Node (test harness) exports — pure functions only. */
  module.exports = {
    dailyHistoryFromCsv: dailyHistoryFromCsv,
    dailyHistoryFromJson: dailyHistoryFromJson,
    buildComparison: buildComparison,
    blendPredictions: blendPredictions,
    comparisonMetrics: comparisonMetrics,
    buildComparisonChart: buildComparisonChart,
    evaluationSegments: evaluationSegments,
    selectComparisonRange: selectComparisonRange,
    analyzeErrors: analyzeErrors,
    largestMisses: largestMisses,
    buildErrorChart: buildErrorChart,
    buildWeightChart: buildWeightChart,
    buildForecastModel: buildForecastModel,
    forecastRows: forecastRows,
    niceTicks: niceTicks,
    integerTicks: integerTicks,
    seriesValueAt: seriesValueAt
  };
}
