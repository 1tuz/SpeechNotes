import palettes from './palettes.json';

// Порт Theme.kt: генерация Material-схемы из триплета (background, text, accent)
// с точными override'ами Metal и Graphite, как в Android-приложении.
export type ThemeMode = 'system' | 'light' | 'dark';

type Triplet = { light: string[]; dark: string[]; name: string };

export const paletteList: Array<{ id: string; name: string }> = Object.entries(palettes as Record<string, Triplet>).map(([id, p]) => ({ id, name: p.name }));

// Миниатюра для списка палитр: фон и акцент светлой темы.
export function palettePreview(id: string): { bg: string; accent: string } {
  const palette = (palettes as Record<string, Triplet>)[id] ?? (palettes as Record<string, Triplet>).metal;
  return { bg: `#${palette.light[0]}`, accent: `#${palette.light[2]}` };
}

type Vars = Record<string, string>;

const channel = (hex: string, i: number) => parseInt(hex.slice(i * 2, i * 2 + 2), 16) / 255;
const luminance = (hex: string) => 0.299 * channel(hex, 0) + 0.587 * channel(hex, 1) + 0.114 * channel(hex, 2);
const blend = (a: string, b: string, fraction: number) => {
  const parts = [0, 1, 2].map((i) => Math.round((channel(a, i) + (channel(b, i) - channel(a, i)) * fraction) * 255));
  return parts.map((v) => v.toString(16).padStart(2, '0')).join('');
};
const contentColor = (hex: string) => {
  const l = luminance(hex);
  const blackContrast = (l + 0.05) / 0.05;
  const whiteContrast = 1.05 / (l + 0.05);
  return blackContrast >= whiteContrast ? '000000' : 'ffffff';
};
const contrastRatioWith = (a: string, b: string) => {
  const la = luminance(a), lb = luminance(b);
  return (Math.max(la, lb) + 0.05) / (Math.min(la, lb) + 0.05);
};
const ensureContrast = (color: string, background: string, minimumRatio = 4.5) => {
  if (contrastRatioWith(color, background) >= minimumRatio) return color;
  // Направление подмешивания сохраняет полярность исходного цвета: светлый тянем к
  // белому, тёмный — к чёрному. Выбор по максимальному контрасту к фону на тёмных
  // темах всегда выбирал чёрный и затемнял светлый текст до нечитаемого.
  const target = luminance(color) >= luminance(background) ? 'ffffff' : '000000';
  let low = 0, high = 1;
  for (let i = 0; i < 16; i++) {
    const middle = (low + high) / 2;
    if (contrastRatioWith(blend(color, target, middle), background) >= minimumRatio) high = middle;
    else low = middle;
  }
  return blend(color, target, high);
};

// Приглушение вторичного текста. В тёмных темах чёрный/почти чёрный запрещён:
// тянем текст к поверхности лишь слегка, контраст ≥3:1 к наивысшему контейнеру.
// Если он недостижим (на Dracula даже чистый белый даёт 2.97:1), фолбэк сверяется
// с поверхностью, на которой текст лежит: формула Android здесь отдаёт полный цвет
// текста, а не тёмный эквивалент.
const dimVariant = (text: string, surface: string, dark: boolean, containerHighest: string) => {
  const dimmed = blend(text, surface, dark ? 0.18 : 0.22);
  if (contrastRatioWith(dimmed, containerHighest) >= 3) return dimmed;
  return contrastRatioWith(text, surface) >= 4.5 ? text : ensureContrast(text, surface);
};

const schemeVars = (paletteId: string, dark: boolean): Vars => {
  const palette = (palettes as Record<string, Triplet>)[paletteId] ?? (palettes as Record<string, Triplet>).metal;
  const [bg, text, accent] = dark ? palette.dark : palette.light;
  const surface = bg;
  const containerHigh = dark ? blend(surface, text, 0.12) : blend(surface, text, 0.06);
  const containerHighest = dark ? blend(surface, text, 0.17) : blend(surface, text, 0.09);
  const primaryContainer = dark ? blend(surface, accent, 0.28) : blend(surface, accent, 0.14);
  const secondary = dark ? blend(accent, text, 0.22) : blend(accent, text, 0.2);
  const secondaryContainer = dark ? blend(surface, secondary, 0.24) : blend(surface, secondary, 0.12);
  const vars: Vars = {
    '--surface': surface,
    '--container': dark ? blend(surface, text, 0.06) : blend(surface, text, 0.025),
    '--card': containerHigh,
    '--high': containerHighest,
    '--selected': secondaryContainer,
    '--text': text,
    // Вторичный текст: формула Android для генерируемых тёмных палитр отдаёт полный
    // цвет текста — приглушаем к поверхности, сохраняя читаемость (≥3:1).
    '--muted': dimVariant(text, surface, dark, containerHighest),
    '--primary': accent,
    '--on-primary': contentColor(accent),
    '--selected-strong': primaryContainer,
    '--on-selected': contentColor(primaryContainer),
    '--outline': dark ? blend(text, surface, 0.38) : blend(text, surface, 0.48),
    '--error': dark ? 'ffb4ab' : 'b3261e',
    '--error-container': dark ? '93000a' : 'ffdad6',
    '--on-error-container': dark ? 'ffdad6' : '410002',
    // Фиксированные семантические цвета записи из AppChrome.kt, единые для всех палитр.
    '--success': dark ? '93c0a6' : '3f6c50',
    '--recording': dark ? 'e5a18d' : 'b95847',
    '--snackbar-bg': text,
    '--snackbar-text': bg,
  };
  return vars;
};

// Полные переопределения как в metalColorScheme()/graphiteColorScheme().
const metalOverride: Record<'dark' | 'light', Vars> = {
  dark: {
    '--primary': 'b0cddf', '--on-primary': '173344',
    '--selected-strong': '354956', '--on-selected': 'd4e8f4',
    '--card': '303840', '--high': '39434d', '--container': '22282e', '--surface': '14181c',
    '--text': 'e0e5ea', '--muted': 'aab8c3', '--outline': '76838d',
    '--error': 'ffb4ab',
  },
  light: {
    '--primary': '365f75', '--on-primary': 'ffffff',
    '--selected-strong': 'cee5f4', '--on-selected': '102f40',
    '--card': 'e4eaed', '--high': 'dce4e8', '--container': 'ebeff1', '--surface': 'f7f9fa',
    '--text': '191d20', '--muted': '404c53', '--outline': '707d85',
    '--error': 'b3261e',
  },
};
const graphiteOverride: Record<'dark' | 'light', Vars> = {
  dark: {
    '--primary': 'dedede', '--on-primary': '202020',
    '--selected-strong': '383838', '--on-selected': 'eeeeee',
    '--card': '292929', '--high': '353535', '--container': '222222', '--surface': '151515',
    '--text': 'ececec', '--muted': 'aaaaaa', '--outline': '777777',
    '--error': 'ffb4ab',
  },
  light: {
    '--primary': '333333', '--on-primary': 'ffffff',
    '--selected-strong': 'dddddb', '--on-selected': '202020',
    '--card': 'eaeae8', '--high': 'dededc', '--container': 'eeeeec', '--surface': 'f8f8f7',
    '--text': '202020', '--muted': '666666', '--outline': '808080',
    '--error': 'ba1a1a',
  },
};

export function isDarkMode(mode: ThemeMode): boolean {
  return mode === 'dark' || (mode === 'system' && typeof matchMedia === 'function' && matchMedia('(prefers-color-scheme: dark)').matches);
}

export function applyTheme(paletteId: string, mode: ThemeMode): boolean {
  const dark = isDarkMode(mode);
  document.documentElement.dataset.theme = dark ? 'dark' : 'light';
  const root = document.documentElement.style;
  const vars = schemeVars(paletteId, dark);
  if (paletteId === 'metal') Object.assign(vars, metalOverride[dark ? 'dark' : 'light']);
  if (paletteId === 'graphite') Object.assign(vars, graphiteOverride[dark ? 'dark' : 'light']);
  for (const [key, value] of Object.entries(vars)) root.setProperty(key, `#${value}`);
  return dark;
}
