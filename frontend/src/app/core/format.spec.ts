import {
  formatBytes,
  formatCount,
  formatDuration,
  formatTotalDuration,
  formatDate,
} from './format';

describe('format helpers', () => {
  it('formats clip durations', () => {
    expect(formatDuration(0)).toBe('0:00');
    expect(formatDuration(65_000)).toBe('1:05');
    expect(formatDuration(3_725_000)).toBe('1:02:05');
  });

  it('formats total runtimes for dashboards', () => {
    expect(formatTotalDuration(0)).toBe('0 min');
    expect(formatTotalDuration(390_000)).toBe('7 min');
    expect(formatTotalDuration(3_900_000)).toBe('1 h 5 min');
  });

  it('formats byte sizes', () => {
    expect(formatBytes(512)).toBe('512 B');
    expect(formatBytes(1536)).toBe('1.5 KB');
    expect(formatBytes(5 * 1024 * 1024)).toBe('5.0 MB');
  });

  it('shortens large counts', () => {
    expect(formatCount(42)).toBe('42');
    expect(formatCount(1500)).toBe('1.5k');
    expect(formatCount(2_400_000)).toBe('2.4M');
  });

  it('formats ISO dates', () => {
    expect(formatDate('2026-05-01T12:00:00Z')).toContain('2026');
    expect(formatDate(null)).toBe('');
  });
});
