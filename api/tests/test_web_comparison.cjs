const assert = require('node:assert/strict');
const { readFileSync } = require('node:fs');
const vm = require('node:vm');
const { test } = require('node:test');
const {
  buildComparison, dailyHistoryFromCsv, dailyHistoryFromJson, blendPredictions,
  comparisonMetrics, buildComparisonChart, buildWeightChart, buildForecastModel,
  evaluationSegments, selectComparisonRange, analyzeErrors, largestMisses, buildErrorChart,
  niceTicks, integerTicks, seriesValueAt, forecastRows
} = require('../app/static/app.js');

test('short chart ranges use one tick per day within the data bounds', () => {
  assert.deepEqual(integerTicks(20, 20, 7), [20]);
  assert.deepEqual(integerTicks(19.5, 20.5, 7), [20]);
  assert.deepEqual(integerTicks(20, 21, 7), [20, 21]);
  assert.deepEqual(integerTicks(20, 120, 7), [20, 40, 60, 80, 100, 120]);
});

function fixture() {
  const history = dailyHistoryFromCsv('TBF,DaysSinceStart\n0,0\n24,1\n0,1\n48,3\n0,3\n24,4\n');
  function response(id, predictions) {
    return {
      project: {project_id: 'demo'}, model: {model_id: id, feature_set: 'anchored_25_no_text'},
      protocol: 'eval', warmup: {first_day: 0, last_day: 1, mean_daily_failures: 1.5},
      days: [0, 2, 1].map((target, i) => ({
        day: 2 + i, target, prediction: predictions[i], raw_prediction: predictions[i]
      }))
    };
  }
  return {history, lstm: response('lstm', [0, 0, 1]), transformer: response('transformer', [1, 2, 1])};
}

test('matched same-day scores, causal baselines and exact slider endpoints', () => {
  const {history, lstm, transformer} = fixture();
  const c = buildComparison(lstm, transformer, history);
  assert.deepEqual(c.days, [2, 3, 4]);
  assert.deepEqual(c.predictions.zero, [0, 0, 0]);
  assert.deepEqual(c.predictions.persistence, [2, 0, 2]);
  assert.deepEqual(c.predictions.meanRate, [1.5, 1.5, 1.5]);
  assert.deepEqual(c.predictions.equal, [0.5, 1, 1]);
  assert.deepEqual(blendPredictions(c.predictions.lstm, c.predictions.transformer, 0), c.predictions.transformer);
  assert.deepEqual(blendPredictions(c.predictions.lstm, c.predictions.transformer, 100), c.predictions.lstm);
  assert.equal(c.maeByWeight.length, 101);
  assert.equal(c.maeByWeight[0], c.metrics.transformer.mae);
  assert.equal(c.maeByWeight[50], c.metrics.equal.mae);
  assert.equal(c.maeByWeight[100], c.metrics.lstm.mae);
  const m = comparisonMetrics(c.actual, c.predictions.equal);
  assert.equal(m.mae, 0.5);
  assert.equal(m.rmse, Math.sqrt(1.25 / 3));
  assert.equal(m.totalError, -0.5);
});

test('previews skip missing TBF and day values instead of treating them as day zero', () => {
  const csv = dailyHistoryFromCsv('TBF,DaysSinceStart\n,0\n0,1\n2,\n3,3\n');
  const json = dailyHistoryFromJson({rows: [
    {TBF: null, DaysSinceStart: 0},
    {TBF: 0, DaysSinceStart: 1},
    {TBF: 2, DaysSinceStart: null},
    {TBF: 3, DaysSinceStart: 3}
  ]});
  assert.deepEqual(csv, json);
  assert.deepEqual(csv.days.map(d => d.count), [1, 0, 1]);
});

test('rejects mismatched days, targets and warm-up windows before calculating baselines', () => {
  const {history, lstm, transformer} = fixture();
  const wrongDay = {...transformer, days: transformer.days.slice().reverse()};
  assert.throws(() => buildComparison(lstm, wrongDay, history), /Held-out days/);
  const wrongActual = {...transformer, days: transformer.days.map(d => ({...d, target: d.target + 1}))};
  assert.throws(() => buildComparison(lstm, wrongActual, history), /observed counts/);
  const wrongWarmup = {...transformer, warmup: {...transformer.warmup, last_day: 0}};
  assert.throws(() => buildComparison(lstm, wrongWarmup, history), /warm-up window/);
  assert.throws(() => buildComparison(lstm, transformer, null), /persistence baseline/);
});

test('cumulative charts count only evaluated days and preserve the fixed and selected weights', () => {
  const {history, lstm, transformer} = fixture();
  const c = buildComparison(lstm, transformer, history);
  const chart = buildComparisonChart(c, c.predictions.equal, {
    cumulative: true, showRaw: false, visible: new Set(['actual', 'equal', 'custom']), weight: 50
  });
  assert.deepEqual(chart.series.map(s => s.id), ['actual', 'equal']);
  assert.deepEqual(chart.series[0].ys, [0, 2, 3]);
  assert.deepEqual(chart.series[1].ys, [0.5, 1.5, 2.5]);
  assert.deepEqual(buildWeightChart(c, 70).series.slice(1).map(s => s.xs), [[50], [70]]);
});

test('split boundaries and inclusive custom range preserve original predictions and baselines', () => {
  const {history, lstm, transformer} = fixture();
  for (let day = 5; day <= 100; day++) {
    history.days.push({ day, count: 0 });
    lstm.days.push({ day, target: 0, prediction: 1, raw_prediction: 2 });
    transformer.days.push({ day, target: 0, prediction: 0, raw_prediction: 0.5 });
  }
  const c = buildComparison(lstm, transformer, history);
  assert.deepEqual(evaluationSegments(c), [
    { label: 'Warm-up', first: 0, last: 1 },
    { label: 'Held-out evaluation', first: 2, last: 100 }
  ]);
  assert.deepEqual(evaluationSegments({...c, historyStart: -10})[0],
    { label: 'Earlier history', first: -10, last: -1 });
  assert.equal(c.days.length, 99);
  assert.throws(() => selectComparisonRange(c, 2, 92), /at most 90/);
  assert.throws(() => selectComparisonRange(c, 1, 3), /within held-out/);
  assert.throws(() => selectComparisonRange(c, 2, 101), /within held-out/);
  assert.throws(() => selectComparisonRange(c, 4, 3), /within held-out/);
  assert.throws(() => selectComparisonRange(c, 3.5, 4), /within held-out/);

  const range = selectComparisonRange(c, 4, 93);
  assert.equal(range.days.length, 90);
  assert.equal(range.predictions.persistence[0], 2); // actual on day 3, outside selection
  assert.equal(range.lstmRaw[1], 2);
  assert.equal(range.maeByWeight[50], range.metrics.equal.mae);
  assert.equal(c.days.length, 99);
  const single = selectComparisonRange(c, 4, 4);
  assert.deepEqual(single.days, [4]);
  assert.equal(single.metrics.persistence.mae, 1);
});

test('error analysis handles both cancellation and ties, and an empty activity group', () => {
  const {history, lstm, transformer} = fixture();
  lstm.days[1].prediction = 1;
  transformer.days[1].prediction = 3;
  lstm.days[2].prediction = 2;
  transformer.days[2].prediction = 3;
  const c = buildComparison(lstm, transformer, history);
  const result = analyzeErrors(c, c.predictions.equal);
  assert.deepEqual(result.groups, {zero: 1, reporting: 2});
  assert.deepEqual(result.breakdown[0], ['LSTM', 0, 1]);
  assert.deepEqual([result.same, result.opposite, result.exact], [1, 1, 1]);
  assert.deepEqual([result.better, result.between, result.tied], [1, 2, 0]);
  assert.equal(analyzeErrors(c, c.predictions.lstm).tied, 3);
  assert.deepEqual(largestMisses(c).map(row => row.day), [4, 2, 3]);

  const chart = buildErrorChart(c, c.predictions.equal, 3);
  assert.equal(chart.signed, true);
  assert.equal(chart.focusDay, 3);
  assert.deepEqual(chart.series.map(line => line.ys), [[0, -1, 1], [1, 1, 2], [0.5, 0, 1.5]]);
  const zeroDay = selectComparisonRange(c, 2, 2);
  assert.deepEqual(analyzeErrors(zeroDay, zeroDay.predictions.equal).breakdown[0], ['LSTM', 0, null]);
});

test('cumulative forecast uses API origin and total even if the browser preview differs', () => {
  const payload = {
    project: {project_id: 'demo', n_events_used: 2, first_day: 0, last_day: 1},
    days: [{day: 2, prediction: 1.5, raw_prediction: 2}]
  };
  const matching = dailyHistoryFromCsv('DaysSinceStart,TBF\n0,0\n1,24\n');
  const mismatches = [
    null,
    dailyHistoryFromCsv('DaysSinceStart,TBF\n0,0\n'),
    dailyHistoryFromCsv('DaysSinceStart,TBF\n0,0\n0,0\n1,24\n'),
    dailyHistoryFromCsv('DaysSinceStart,TBF\n1,0\n1,0\n')
  ];
  for (const history of [matching, ...mismatches]) {
    const model = buildForecastModel(payload, history, {cumulative: true, showRaw: true});
    assert.equal(model.historyMatches, history === matching);
    assert.equal(model.series.some(s => s.id === 'history'), history === matching);
    assert.deepEqual(model.series.find(s => s.id === 'forecast').xs, [1, 2]);
    assert.deepEqual(model.series.find(s => s.id === 'forecast').ys, [2, 3.5]);
    assert.deepEqual(model.series.find(s => s.id === 'raw').ys, [2, 4]);
    assert.equal(model.bands[0].from, 1.5);
  }
  const daily = buildForecastModel(payload, matching, {});
  assert.deepEqual(daily.series.find(s => s.id === 'forecast').xs, [2]);
  assert.deepEqual(daily.series.find(s => s.id === 'forecast').ys, [1.5]);
});

test('forecast rows accumulate only new reports and preserve project days', () => {
  const rows = forecastRows([
    {step: 1, day: 4604, prediction: 1.25},
    {step: 2, day: 4605, prediction: 0},
    {step: 3, day: 4606, prediction: 0.5}
  ]);
  assert.deepEqual(rows, [[1, 4604, 1.25, 1.25], [2, 4605, 0, 1.25], [3, 4606, 0.5, 1.75]]);
});

test('forecast tooltips only show values on days the series contains', () => {
  const history = dailyHistoryFromCsv('TBF,DaysSinceStart\n0,0\n24,1\n');
  const payload = {
    project: {first_day: 0, last_day: 1, n_events_used: 2},
    days: [{day: 2, prediction: 0.9}, {day: 3, prediction: 0.1}]
  };
  const [observed, forecast] = buildForecastModel(payload, history, {}).series;
  assert.equal(seriesValueAt(observed, 1), 1);
  assert.equal(seriesValueAt(observed, 2), null);
  assert.equal(seriesValueAt(forecast, 1), null);
  assert.equal(seriesValueAt(forecast, 2), 0.9);
});

function loadWebApp() {
  const context = vm.createContext({});
  vm.runInContext(readFileSync(require.resolve('../app/static/app.js'), 'utf8'), context);
  return context;
}

test('CSV history skips space-only lines before the header and preserves multiline fields', () => {
  const csv = '  \r\n\t\r\nTBF,DaysSinceStart,Description\r\n0,0,"first\r\nsecond"\r\n24,1,another\r\n';
  assert.deepEqual(dailyHistoryFromCsv(csv), dailyHistoryFromCsv('TBF,DaysSinceStart\n0,0\n24,1\n'));
});

test('fractional and tiny signed chart ticks keep distinct labels', () => {
  const {tickLabel} = loadWebApp();
  assert.ok(niceTicks(-1e-13, 1e-13, 5).length < 10);
  assert.deepEqual(niceTicks(0, 0.0004, 5).map(tickLabel),
    ['0', '0.0001', '0.0002', '0.0003', '0.0004']);
  const signedTicks = niceTicks(-2e-13, 2e-13, 4);
  const labels = signedTicks.map(tickLabel);
  assert.deepEqual(labels, ['-2e-13', '-1e-13', '0', '1e-13', '2e-13']);
});

test('error chart keeps its model order when comparison series are reordered', () => {
  const context = loadWebApp();
  context.COMPARISON_SERIES.reverse();
  const {history, lstm, transformer} = fixture();
  const comparison = buildComparison(lstm, transformer, history);
  const chart = context.buildErrorChart(comparison, comparison.predictions.equal, null);
  assert.deepEqual(Array.from(chart.series, series => series.id), ['lstm', 'transformer', 'custom']);
});

test('comparison PNG legend includes the selected ensemble weight and raw series', () => {
  const context = loadWebApp();
  const {history, lstm, transformer} = fixture();
  const comparison = buildComparison(lstm, transformer, history);
  const custom = blendPredictions(comparison.predictions.lstm, comparison.predictions.transformer, 75);
  const chartModel = buildComparisonChart(comparison, custom, {
    visible: new Set(['actual', 'lstm', 'transformer', 'equal', 'custom']), showRaw: true, weight: 75
  });
  const canvas = { width: 440, height: 480, __chart: {w: 220, model: chartModel} };
  const labels = [];
  let drawnCanvas;
  let transform;
  const drawing = {
    measureText: text => ({width: text.length * 6}),
    drawImage: image => { drawnCanvas = image; },
    setTransform: (...values) => { transform = values; },
    fillText: (text, x, y) => labels.push({text, x, y}),
    fillRect() {}, setLineDash() {}, beginPath() {}, moveTo() {}, lineTo() {}, stroke() {}
  };
  const exportCanvas = {getContext: () => drawing, toDataURL: () => 'data:image/png;base64,stub'};
  const link = {click() { this.clicked = true; }, remove() {}};
  context.document = {
    createElement: tag => tag === 'canvas' ? exportCanvas : link,
    body: {appendChild() {}}
  };

  context.exportPng(canvas, 'demo.png');

  assert.equal(drawnCanvas, canvas);
  assert.equal(exportCanvas.width, canvas.width);
  assert.ok(exportCanvas.height > canvas.height);
  assert.deepEqual(transform, [2, 0, 0, 2, 0, canvas.height]);
  assert.deepEqual(labels.map(label => label.text),
    ['Observed', 'LSTM', 'Transformer', '50/50 ensemble', 'Custom ensemble (75% LSTM)',
      'LSTM raw', 'Transformer raw']);
  assert.ok(new Set(labels.map(label => label.y)).size > 1);
  assert.equal(chartModel.hideLegend, true);
  assert.equal(link.download, 'demo.png');
  assert.equal(link.clicked, true);
});

test('a failed forecast clears the previous result and disables both exports', async () => {
  const context = loadWebApp();
  const elements = {
    model: {value: 'lstm'}, horizon: {value: '10'},
    'fc-meta': {textContent: 'Previous forecast'}, 'fc-count': {textContent: '4'},
    'fc-history-note': {hidden: false}, 'fc-tip': {style: {display: 'block'}},
    'fc-png': {disabled: false}, 'fc-csv': {disabled: false}, 'fc-chart': {}
  };
  context.el = id => elements[id];
  context.setBusy = () => {};
  context.startTimer = () => () => 0;
  context.setChips = () => {};
  context.buildTable = () => {};
  context.drawChart = (canvas, model) => { canvas.chart = model; };
  context.setStatus = (message, kind) => { context.status = [message, kind]; };
  context.state.file = {name: 'project.json'};
  context.state.fcPayload = {previousResult: true};
  context.postProject = async () => {
    assert.equal(context.state.fcPayload, null);
    throw new Error('test failure');
  };

  await context.runForecast();

  assert.deepEqual(context.status, ['Forecast failed: test failure', 'error']);
  assert.equal(context.state.fcPayload, null);
  assert.equal(elements['fc-meta'].textContent, '');
  assert.equal(elements['fc-count'].textContent, '0');
  assert.equal(elements['fc-chart'].chart.series.length, 0);
  assert.equal(elements['fc-png'].disabled, true);
  assert.equal(elements['fc-csv'].disabled, true);
});
