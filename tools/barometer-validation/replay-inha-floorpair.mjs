import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { heightAbove } from '../../backend/src/weather/height.ts';

const input = new URL('./inha-floorpair-table2.json', import.meta.url);
const { source, building, columns, pressureUnit, firstFloorHeightM, otherAboveGroundFloorHeightM, rows } =
  JSON.parse(readFileSync(input, 'utf8'));
const [baseline, ...targets] = rows;
assert.equal(pressureUnit, 'hPa');
assert.equal(baseline[0], 1);

const cases = targets.flatMap(([floor, ...pressures], index) => {
  assert.equal(floor, index + 2);
  assert.equal(pressures.length, columns.length - 1);
  const trueHeightM = firstFloorHeightM + (floor - 2) * otherAboveGroundFloorHeightM;
  return pressures.map((pressure, i) => {
    const baselinePressureHpa = baseline[i + 1];
    // Table 2 has no absolute timestamp or temperature. Use SafeLoop's default temperature.
    const uncorrectedM = heightAbove(baselinePressureHpa, pressure, null);
    return { floor, series: columns[i + 1], baselinePressureHpa, pressureHpa: pressure, trueHeightM,
      uncorrectedM, absoluteErrorM: Math.abs(uncorrectedM - trueHeightM), correctedM: null };
  });
});
function summarize(comparisons) {
  const errors = comparisons.map(row => row.absoluteErrorM).sort((a, b) => a - b);
  return {
    n: errors.length,
    meanAbsoluteErrorM: errors.reduce((sum, error) => sum + error, 0) / errors.length,
    meanSignedErrorM: comparisons.reduce((sum, row) => sum + row.uncorrectedM - row.trueHeightM, 0) / errors.length,
    p90AbsoluteErrorM: errors[Math.ceil(errors.length * 0.9) - 1],
    maxAbsoluteErrorM: errors.at(-1),
    within1M: errors.filter(error => error <= 1).length,
    within2M: errors.filter(error => error <= 2).length,
  };
}

const method = {
  scope: 'uncorrected floor height relative to the first floor',
  baseline: 'same phone and pressure condition in Table 2',
  heightReference: '4.5 m from 1F to 2F, then 3.9 m per floor as reported by the paper',
  assumedTemperatureC: 15,
  weatherMatch: 'Table 2 does not provide the measurement date and time',
};
const summary = { ...summarize(cases), matchedWeatherCases: 0 };
const byFloor = targets.map(([floor]) => {
  const comparisons = cases.filter(row => row.floor === floor);
  const estimates = comparisons.map(row => row.uncorrectedM);
  return {
    floor,
    trueHeightM: comparisons[0].trueHeightM,
    minEstimateM: Math.min(...estimates),
    maxEstimateM: Math.max(...estimates),
    ...summarize(comparisons),
  };
});
console.log(JSON.stringify({ source, building, method, summary, byFloor, cases }, null, 2));
