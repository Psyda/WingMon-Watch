// Generates watchface/src/main/res/raw/watchface.xml from the WingMon's themes.
//
//   node tools/gen-face.js [path to the WingMon app]
//
// Without a path it uses WINGMON_DIR, else a WingMon folder next to this project.
//
// A Watch Face Format face is static XML, so it cannot take colors at run time.
// Instead the face carries one copy of the clock per display theme, and the
// "theme" complication (slot 6) says which copy to show. Re-run this after
// adding or editing a theme in the display app, then deploy.
const fs = require('fs');
const path = require('path');

const isApp = (dir) => dir && fs.existsSync(path.join(dir, 'watch.js')) && fs.existsSync(path.join(dir, 'themes.json'));
const beside = path.join(__dirname, '..', '..');
const APP = [process.argv[2], process.env.WINGMON_DIR, ...fs.readdirSync(beside).map((d) => path.join(beside, d))].find(isApp);
if (!APP) {
  console.error('WingMon app not found. Pass its folder: node tools/gen-face.js <path>');
  process.exit(1);
}
const OUT = path.join(__dirname, '..', 'watchface', 'src', 'main', 'res', 'raw', 'watchface.xml');
const themes = require(path.join(APP, 'watch.js')).themes(APP);

const FAMILY = { sans: 'SYNC_TO_DEVICE', mono: 'monospace', serif: 'serif' };
const weight = (w) => (w <= 200 ? 'EXTRA_LIGHT' : w <= 300 ? 'LIGHT' : w <= 400 ? 'NORMAL' : w <= 500 ? 'MEDIUM' : w <= 600 ? 'SEMI_BOLD' : 'BOLD');

// The theme complication is one ranged value carrying everything the face needs
// (see ThemeComplicationService in :datasource):
//   VALUE = theme index + 100 if the second clock is on + 200 if romance mode is on
//   MAX   = 10000 + minutes to add to this watch's time to get the second clock's
//   MIN   = -(second clock color as 0xRRGGBB)
//   TEXT  = the second clock's label
const VALUE = 'round([COMPLICATION.RANGED_VALUE_VALUE])';
const THEME = `(${VALUE} % 100)`;
const SECOND_ON = `(floor(${VALUE} / 100) % 2 == 1)`;
const ROMANCE = `(floor(${VALUE} / 200) % 2 == 1)`;
const RGB = 'round(0 - [COMPLICATION.RANGED_VALUE_MIN])';
const SECOND_COLOR = `colorRgb(floor(${RGB} / 65536), floor(${RGB} / 256) % 256, ${RGB} % 256)`;
const HER_MINUTES = '(([HOUR_0_23] * 60 + [MINUTE] + round([COMPLICATION.RANGED_VALUE_MAX]) - 10000 + 2880) % 1440)';
const HER_HOUR_24 = `floor(${HER_MINUTES} / 60)`;
const HER_HOUR = `([IS_24_HOUR_MODE] ? ${HER_HOUR_24} : ((${HER_HOUR_24} + 11) % 12 + 1))`;
const HER_MINUTE = `(${HER_MINUTES} % 60)`;
const MY_HOUR = '([IS_24_HOUR_MODE] ? [HOUR_0_23] : [HOUR_1_12])';
// Two quick swells at the start of every second: lub-dub.
const BEAT = '1 + 0.28 * clamp(1 - abs([MILLISECOND] - 140) / 140, 0, 1) + 0.14 * clamp(1 - abs([MILLISECOND] - 430) / 130, 0, 1)';

const cdata = (s) => `<![CDATA[${s}]]>`;

// colorFrom: an expression that sets the color at run time (the static color is then only a fallback).
function text({ x, y, w, h, size, color, colorFrom, family, weight: wt = 'NORMAL', align = 'START', template, params }) {
  return `<PartText x="${x}" y="${y}" width="${w}" height="${h}">
  <Text align="${align}">
    <Font family="${family}" size="${size}" weight="${wt}" color="${color}">${colorFrom ? `
      <Transform target="color" value="${colorFrom}" />` : ''}
      <Template>${cdata(template)}${params.map((p) => `<Parameter expression="${p}" />`).join('')}</Template>
    </Font>
  </Text>
</PartText>`;
}

// My clock: hour over minutes, hard against the left edge, no colon.
function myClock(t) {
  const family = FAMILY[t.font];
  // One step heavier than the display's clock: on a watch the digits are much smaller.
  const common = { x: 56, w: 170, h: 96, size: 116, family, weight: weight(t.clockWeight + 100) };
  return [
    text({ ...common, y: 60, color: t.text, template: '%02d', params: [MY_HOUR] }),
    text({ ...common, y: 150, color: t.accent, template: '%s', params: ['[MINUTE_Z]'] }),
  ].join('\n');
}

// Where the right-hand column starts: just clear of the clock's digits in the widest (monospace) theme.
const COLUMN_X = 210;

// The second clock: time and label, at x. Its color always comes from the complication.
function secondClock(t, x) {
  const family = FAMILY[t.font];
  const common = { x, w: 430 - x, color: t.text, colorFrom: SECOND_COLOR, family };
  return [
    text({ ...common, y: 88, h: 52, size: 48, weight: weight(t.clockWeight + 100), template: '%02d:%02d', params: [HER_HOUR, HER_MINUTE] }),
    text({ ...common, y: 138, h: 22, size: 16, weight: 'SEMI_BOLD', template: '%s', params: ['[COMPLICATION.TEXT]'] }),
  ].join('\n');
}

const condition = (name, expression, yes, no) => `<Condition>
  <Expressions>
    <Expression name="${name}">${cdata(expression)}</Expression>
  </Expressions>
  <Compare expression="${name}">
    <Group x="0" y="0" width="450" height="450" name="${name}_yes">
${indent(yes, 6)}
    </Group>
  </Compare>${no ? `
  <Default>
    <Group x="0" y="0" width="450" height="450" name="${name}_no">
${indent(no, 6)}
    </Group>
  </Default>` : ''}
</Condition>`;

// Everything the theme slot draws for one theme.
function themed(t) {
  const family = FAMILY[t.font];
  // Romance mode: a beating heart (a white image, tinted to the clock's color) with the clock beside it.
  const x = COLUMN_X;
  const heart = `<PartImage x="${x}" y="97" width="34" height="34" pivotX="0.5" pivotY="0.5" tintColor="${t.text}">
  <Transform target="scaleX" value="${BEAT}" />
  <Transform target="scaleY" value="${BEAT}" />
  <Transform target="tintColor" value="${SECOND_COLOR}" />
  <Image resource="heart" />
</PartImage>`;
  return [
    `<PartDraw x="0" y="0" width="450" height="450">
  <Rectangle x="0" y="0" width="450" height="450"><Fill color="${t.bg}" /></Rectangle>
</PartDraw>`,
    myClock(t),
    // Date
    text({ x, y: 60, w: 400 - x, h: 30, size: 23, weight: 'MEDIUM', color: t.muted, family, template: '%s · %s %d', params: ['[DAY_OF_WEEK_S]', '[MONTH_S]', '[DAY]'] }),
    condition('second', SECOND_ON, condition('romance', ROMANCE, `${heart}\n${secondClock(t, x + 42)}`, secondClock(t, x))),
    // Heart rate and steps, read by the watch itself.
    `<PartImage x="${x}" y="165" width="24" height="24" tintColor="${t.err}">
  <Image resource="heart" />
</PartImage>`,
    // No reading yet (watch off the wrist, or just put on) shows as dashes, not 0.
    condition('pulse', '[HEART_RATE] > 0',
      text({ x: x + 29, y: 160, w: 58, h: 34, size: 27, weight: 'SEMI_BOLD', color: t.text, family, template: '%d', params: ['round([HEART_RATE])'] }),
      text({ x: x + 29, y: 160, w: 58, h: 34, size: 27, weight: 'SEMI_BOLD', color: t.muted, family, template: '--', params: [] })),
    `<PartImage x="${x + 92}" y="165" width="24" height="24" tintColor="${t.ok}">
  <Image resource="steps" />
</PartImage>`,
    text({ x: x + 121, y: 160, w: 105, h: 34, size: 27, weight: 'SEMI_BOLD', color: t.text, family, template: '%d', params: ['[STEP_COUNT]'] }),
  ].join('\n');
}

const indent = (s, n) => s.split('\n').map((l) => ' '.repeat(n) + l).join('\n');

// An image slot: the :datasource app draws the card in the current theme.
function imageSlot({ id, name, x, y, w, h, service, oval }) {
  return `        <ComplicationSlot slotId="${id}" name="@string/${name}" displayName="@string/${name}"
            x="${x}" y="${y}" width="${w}" height="${h}"
            supportedTypes="SMALL_IMAGE EMPTY" isCustomizable="FALSE">
            <DefaultProviderPolicy
                defaultSystemProvider="EMPTY" defaultSystemProviderType="EMPTY"
                primaryProvider="dev.wingmon.data/dev.wingmon.data.${service}"
                primaryProviderType="SMALL_IMAGE" />
            <${oval ? 'BoundingOval' : 'BoundingBox'} x="0" y="0" width="${w}" height="${h}" />
            <Complication type="SMALL_IMAGE">
                <PartImage x="0" y="0" width="${w}" height="${h}">
                    <Image resource="[COMPLICATION.SMALL_IMAGE]" />
                </PartImage>
            </Complication>
        </ComplicationSlot>`;
}

const [first, ...rest] = themes;

const xml = `<?xml version="1.0" encoding="utf-8"?>
<!--
  GENERATED by tools/gen-face.js from the WingMon themes. Do not edit by hand.

  WingMon: Watch Face Format v1, 450x450 canvas (scales to the Pixel Watch 2's 384x384).
  Slot 6 (theme) paints the background, both clocks and the date in the display's current
  theme. The other slots are cards the :datasource app draws in that same theme.
-->
<WatchFace width="450" height="450">
    <Metadata key="CLOCK_TYPE" value="DIGITAL" />
    <Metadata key="PREVIEW_TIME" value="10:08:32" />

    <Scene backgroundColor="#ff000000">

        <!-- Shown only until the theme slot has data: the clock in the first theme. -->
        <Group x="0" y="0" width="450" height="450" name="fallback">
${indent(myClock(first), 12)}
        </Group>

        <!-- Slot 6: theme. Covers the whole face (a slot only draws inside its bounds), under the cards. -->
        <ComplicationSlot slotId="6" name="@string/slot_theme" displayName="@string/slot_theme"
            x="0" y="0" width="450" height="450"
            supportedTypes="RANGED_VALUE EMPTY" isCustomizable="FALSE">
            <DefaultProviderPolicy
                defaultSystemProvider="EMPTY" defaultSystemProviderType="EMPTY"
                primaryProvider="dev.wingmon.data/dev.wingmon.data.ThemeComplicationService"
                primaryProviderType="RANGED_VALUE" />
            <BoundingBox x="0" y="0" width="450" height="450" />
            <Complication type="RANGED_VALUE">
                <Condition>
                    <Expressions>
${rest.map((t) => `                        <Expression name="${t.id}">${cdata(`${THEME} == ${t.index}`)}</Expression>`).join('\n')}
                    </Expressions>
${rest.map((t) => `                    <Compare expression="${t.id}">
                        <Group x="0" y="0" width="450" height="450" name="${t.id}">
${indent(themed(t), 28)}
                        </Group>
                    </Compare>`).join('\n')}
                    <Default>
                        <Group x="0" y="0" width="450" height="450" name="${first.id}">
${indent(themed(first), 28)}
                        </Group>
                    </Default>
                </Condition>
            </Complication>
        </ComplicationSlot>

${[
  { id: 5, name: 'slot_claude', x: 127, y: 18, w: 196, h: 38, service: 'ClaudeComplicationService' },
  { id: 4, name: 'slot_event', x: COLUMN_X, y: 196, w: 224, h: 56, service: 'NextEventComplicationService' },
  { id: 0, name: 'slot_next_task', x: 24, y: 256, w: 402, h: 64, service: 'NextTaskComplicationService' },
  { id: 1, name: 'slot_play', x: 68, y: 324, w: 62, h: 62, service: 'PlayPauseComplicationService', oval: true },
  { id: 2, name: 'slot_now_playing', x: 134, y: 324, w: 248, h: 62, service: 'NowPlayingComplicationService' },
  { id: 3, name: 'slot_switch', x: 135, y: 390, w: 180, h: 38, service: 'MediaSwitchComplicationService' },
].map(imageSlot).join('\n\n')}
    </Scene>
</WatchFace>
`;

fs.writeFileSync(OUT, xml);
console.log(`Wrote ${OUT} for themes: ${themes.map((t) => t.id).join(', ')}`);
