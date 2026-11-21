#!/usr/bin/env node
/**
 * 从已连接 Android 手机的小米运动健康（com.mi.health）本地日志目录导出睡眠记录。
 *
 * 读取路径（无需 Root，通过 ADB 访问应用外部存储日志）：
 *   /sdcard/Android/data/com.mi.health/files/log/
 *
 * 用法：
 *   node elder-care/tools/export-mi-fitness-sleep.js
 *   node elder-care/tools/export-mi-fitness-sleep.js --days 30
 *   node elder-care/tools/export-mi-fitness-sleep.js --all
 *   node elder-care/tools/export-mi-fitness-sleep.js --from-dir <本地日志目录>
 *   node elder-care/tools/export-mi-fitness-sleep.js --serial <adb设备序列号> --out-dir <输出目录>
 */

'use strict';

const fs = require('fs');
const os = require('os');
const path = require('path');
const { execFileSync } = require('child_process');

const REMOTE_LOG_DIR = '/sdcard/Android/data/com.mi.health/files/log';
const DEFAULT_OUT_DIR = path.join(__dirname, 'exports');

function parseArgs(argv) {
  const opts = {
    days: 30,
    all: false,
    serial: '',
    fromDir: '',
    outDir: DEFAULT_OUT_DIR,
    keepRaw: false,
  };
  for (let i = 0; i < argv.length; i++) {
    const arg = argv[i];
    if (arg === '--days' && i + 1 < argv.length) {
      const n = Number(argv[++i]);
      if (!Number.isFinite(n) || n < 0) throw new Error('--days 必须是非负整数');
      opts.days = Math.floor(n);
      if (opts.days === 0) opts.all = true;
    } else if (arg === '--all') {
      opts.all = true;
    } else if (arg === '--serial' && i + 1 < argv.length) {
      opts.serial = argv[++i];
    } else if (arg === '--from-dir' && i + 1 < argv.length) {
      opts.fromDir = argv[++i];
    } else if (arg === '--out-dir' && i + 1 < argv.length) {
      opts.outDir = argv[++i];
    } else if (arg === '--keep-raw') {
      opts.keepRaw = true;
    } else if (arg === '--help' || arg === '-h') {
      printUsage();
      process.exit(0);
    } else {
      throw new Error(`未知参数: ${arg}`);
    }
  }
  return opts;
}

function printUsage() {
  console.log(`用法:
  node elder-care/tools/export-mi-fitness-sleep.js [选项]

选项:
  --days <N>       导出最近 N 天（默认 30；设为 0 等同于 --all）
  --all            导出日志中能解析到的全部历史日期
  --serial <id>    指定 ADB 设备序列号（多台设备连接时使用）
  --from-dir <dir> 直接解析本地已有日志目录，不执行 adb pull
  --out-dir <dir>  输出目录（默认: ${DEFAULT_OUT_DIR}）
  --keep-raw       保留从手机拉取的原始日志文件
  -h, --help       显示帮助`);
}

function pad2(n) {
  return String(n).padStart(2, '0');
}

function formatWithOffset(epochSec, offsetSec = 8 * 3600) {
  const d = new Date((epochSec + offsetSec) * 1000);
  return {
    date: `${d.getUTCFullYear()}-${pad2(d.getUTCMonth() + 1)}-${pad2(d.getUTCDate())}`,
    time: `${pad2(d.getUTCHours())}:${pad2(d.getUTCMinutes())}`,
    dateTime: `${d.getUTCFullYear()}-${pad2(d.getUTCMonth() + 1)}-${pad2(d.getUTCDate())} ${pad2(d.getUTCHours())}:${pad2(d.getUTCMinutes())}`,
  };
}

function getLocalDateStr(dateObj) {
  return `${dateObj.getFullYear()}-${pad2(dateObj.getMonth() + 1)}-${pad2(dateObj.getDate())}`;
}

function addDays(dateStr, delta) {
  const [y, m, d] = dateStr.split('-').map(Number);
  const dt = new Date(Date.UTC(y, m - 1, d + delta));
  return `${dt.getUTCFullYear()}-${pad2(dt.getUTCMonth() + 1)}-${pad2(dt.getUTCDate())}`;
}

function runAdb(args, serial) {
  const fullArgs = serial ? ['-s', serial, ...args] : args;
  return execFileSync('adb', fullArgs, { encoding: 'utf8', stdio: ['ignore', 'pipe', 'pipe'] });
}

function ensureSingleAdbDevice(serial) {
  const out = execFileSync('adb', ['devices'], { encoding: 'utf8' });
  const lines = out
    .split(/\r?\n/)
    .slice(1)
    .map(l => l.trim())
    .filter(l => l && !l.startsWith('*'));
  const online = lines
    .map(l => l.split(/\s+/))
    .filter(parts => parts[1] === 'device')
    .map(parts => parts[0]);
  if (online.length === 0) {
    throw new Error('未检测到处于 device 状态的 ADB 手机，请检查 USB 调试连接。');
  }
  if (serial) {
    if (!online.includes(serial)) {
      throw new Error(`指定设备 ${serial} 未连接，当前可用设备: ${online.join(', ')}`);
    }
    return serial;
  }
  if (online.length > 1) {
    throw new Error(`检测到多台设备 (${online.join(', ')})，请使用 --serial 指定目标设备。`);
  }
  return online[0];
}

function pullLogsFromDevice(serial, destDir) {
  fs.mkdirSync(destDir, { recursive: true });
  runAdb(['pull', REMOTE_LOG_DIR, destDir], serial);
  const pulledSubdir = path.join(destDir, 'log');
  return fs.existsSync(pulledSubdir) ? pulledSubdir : destDir;
}

function parseDailyReportLine(line, filename) {
  const m = line.match(
    /^(\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}\.\d+)\|[^|]*\|[^|]*\|[^|]*\|\[DailyReportDao\] >> queryDailyReportEntitySync: dataType = SLEEP, time = (\d+), entity = FitnessDailyReportEntity\(.*?value='(\{.*?\})'/
  );
  if (!m) return null;

  const logTimestamp = m[1];
  const dayEpoch = Number(m[2]);
  let val;
  try {
    val = JSON.parse(m[3]);
  } catch {
    return null;
  }

  const totalMin = Number(val.total_duration || 0);
  if (totalMin <= 0) return null;

  const offsetSec = Number.isFinite(Number(val.zone_offset)) ? Number(val.zone_offset) : 8 * 3600;
  const date = formatWithOffset(dayEpoch, offsetSec).date;
  const segments = Array.isArray(val.segment_details) ? val.segment_details : [];

  const sortedSegs = [...segments].sort((a, b) => (a.bedtime || 0) - (b.bedtime || 0));
  const mainSeg = sortedSegs.reduce((best, cur) => (!best || (cur.duration || 0) > (best.duration || 0) ? cur : best), null);
  const firstBedtime = sortedSegs.length ? Number(sortedSegs[0].bedtime || 0) : 0;
  const lastWake = sortedSegs.length ? Number(sortedSegs[sortedSegs.length - 1].wake_up_time || 0) : 0;

  return {
    date,
    bedtime: firstBedtime ? formatWithOffset(firstBedtime, offsetSec).dateTime : null,
    wakeUpTime: lastWake ? formatWithOffset(lastWake, offsetSec).dateTime : null,
    bedtimeEpoch: firstBedtime || null,
    wakeUpEpoch: lastWake || null,
    totalMinutes: totalMin,
    deepMinutes: Number(val.sleep_deep_duration ?? 0),
    lightMinutes: Number(val.sleep_light_duration ?? 0),
    remMinutes: val.sleep_rem_duration != null ? Number(val.sleep_rem_duration) : null,
    awakeMinutes: Number(val.sleep_awake_duration ?? 0),
    score: val.sleep_score != null ? Number(val.sleep_score) : null,
    outperformedPercent: val.sleep_score_outperformed_percent != null ? Number(val.sleep_score_outperformed_percent) : null,
    avgHr: val.avg_hr ? Number(val.avg_hr) : null,
    avgSpo2: val.avg_spo2 ? Number(val.avg_spo2) : null,
    snoreSeconds: mainSeg && mainSeg.total_snore_time != null ? Number(mainSeg.total_snore_time) : null,
    segmentCount: sortedSegs.length,
    sources: Array.isArray(val.sidList) ? val.sidList : [],
    logFile: filename,
    logTimestamp,
    hasSegmentDetails: sortedSegs.length > 0,
    segments: sortedSegs.map(s => ({
      bedtime: s.bedtime ? formatWithOffset(s.bedtime, offsetSec).dateTime : null,
      wakeUpTime: s.wake_up_time ? formatWithOffset(s.wake_up_time, offsetSec).dateTime : null,
      durationMinutes: Number(s.duration || 0),
      deepMinutes: Number(s.sleep_deep_duration || 0),
      lightMinutes: Number(s.sleep_light_duration || 0),
      awakeMinutes: Number(s.sleep_awake_duration || 0),
      awakeCount: Number(s.awake_count || 0),
      itemsCount: Array.isArray(s.items) ? s.items.length : 0,
    })),
  };
}

function parseAllDaySleepReportLine(line, filename) {
  const tsMatch = line.match(/^(\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}\.\d+)\|/);
  const bodyMatch = line.match(/AllDaySleepReport\{([^}]+)\}/);
  if (!bodyMatch) return null;
  const body = bodyMatch[1];

  const numField = name => {
    const m = body.match(new RegExp(`${name}\\s*=\\s*(-?\\d+|null)`));
    if (!m || m[1] === 'null') return null;
    return Number(m[1]);
  };

  const totalMin = numField('totalDuration');
  if (!totalMin || totalMin <= 0) return null;

  const timeSec = numField('time');
  const dateFromStr = body.match(/timestamp\s*=\s*(\d{4}-\d{2}-\d{2})/);
  const date = dateFromStr ? dateFromStr[1] : (timeSec ? formatWithOffset(timeSec).date : null);
  if (!date) return null;

  return {
    date,
    bedtime: null,
    wakeUpTime: null,
    bedtimeEpoch: null,
    wakeUpEpoch: null,
    totalMinutes: totalMin,
    deepMinutes: numField('deepDuration') ?? 0,
    lightMinutes: numField('lightDuration') ?? 0,
    remMinutes: numField('remDuration'),
    awakeMinutes: numField('awakeDuration') ?? 0,
    score: numField('score'),
    outperformedPercent: numField('scoreOutperformedPercent'),
    avgHr: numField('avgHr') || null,
    avgSpo2: numField('avgSpo2') || null,
    snoreSeconds: null,
    segmentCount: numField('segmentList\\.size') ?? 0,
    sources: [],
    logFile: filename,
    logTimestamp: tsMatch ? tsMatch[1] : '',
    hasSegmentDetails: false,
    segments: [],
  };
}

function pickBetterRecord(existing, candidate) {
  if (!existing) return candidate;
  if (candidate.hasSegmentDetails && !existing.hasSegmentDetails) return candidate;
  if (!candidate.hasSegmentDetails && existing.hasSegmentDetails) return existing;
  if (candidate.totalMinutes !== existing.totalMinutes) {
    return candidate.totalMinutes > existing.totalMinutes ? candidate : existing;
  }
  return candidate.logTimestamp > existing.logTimestamp ? candidate : existing;
}

function collectSleepFromLogDir(logDir) {
  const byDate = new Map();
  const files = fs.readdirSync(logDir)
    .filter(f => f.startsWith('XiaomiFit.') && (f.endsWith('.log') || /\.log\.bak\.\d+$/.test(f)))
    .sort();

  for (const fn of files) {
    const fullPath = path.join(logDir, fn);
    const stat = fs.statSync(fullPath);
    if (!stat.isFile()) continue;

    const lines = fs.readFileSync(fullPath, 'utf8').split(/\r?\n/);
    for (const line of lines) {
      if (!line) continue;
      if (line.includes('queryDailyReportEntitySync: dataType = SLEEP')) {
        const rec = parseDailyReportLine(line, fn);
        if (rec) byDate.set(rec.date, pickBetterRecord(byDate.get(rec.date), rec));
      } else if (line.includes('AllDaySleepReport{')) {
        const rec = parseAllDaySleepReportLine(line, fn);
        if (rec) byDate.set(rec.date, pickBetterRecord(byDate.get(rec.date), rec));
      }
    }
  }
  return { byDate, scannedFiles: files };
}

function csvCell(val) {
  if (val === null || val === undefined) return '';
  const s = String(val);
  if (/[",\r\n]/.test(s)) return `"${s.replace(/"/g, '""')}"`;
  return s;
}

function buildCsv(records) {
  const header = [
    '日期',
    '入睡时间',
    '起床时间',
    '总睡眠(分钟)',
    '总睡眠(小时)',
    '深睡(分钟)',
    '浅睡(分钟)',
    'REM(分钟)',
    '清醒(分钟)',
    '睡眠评分',
    '击败比例(%)',
    '鼾声时长(秒)',
    '分段数',
    '数据源',
    '日志来源',
  ];
  const rows = [header.map(csvCell).join(',')];
  for (const r of records) {
    rows.push([
      r.date,
      r.bedtime || '',
      r.wakeUpTime || '',
      r.totalMinutes,
      (r.totalMinutes / 60).toFixed(2),
      r.deepMinutes,
      r.lightMinutes,
      r.remMinutes ?? '',
      r.awakeMinutes,
      r.score ?? '',
      r.outperformedPercent ?? '',
      r.snoreSeconds ?? '',
      r.segmentCount,
      r.sources.join(';'),
      r.logFile,
    ].map(csvCell).join(','));
  }
  return '\uFEFF' + rows.join('\r\n') + '\r\n';
}

function computeSummary(records, startDate, endDate) {
  const dateSet = new Set(records.map(r => r.date));
  const missingDates = [];
  if (startDate && endDate) {
    let cur = startDate;
    while (cur <= endDate) {
      if (!dateSet.has(cur)) missingDates.push(cur);
      cur = addDays(cur, 1);
    }
  }
  const n = records.length;
  const avg = arr => (arr.length ? Number((arr.reduce((a, b) => a + b, 0) / arr.length).toFixed(1)) : null);
  const scores = records.map(r => r.score).filter(v => v != null);
  const staged = records.filter(r => (r.deepMinutes + r.lightMinutes) > 0);
  return {
    rangeStart: startDate,
    rangeEnd: endDate,
    foundDays: n,
    missingDays: missingDates.length,
    missingDates,
    avgTotalMinutes: avg(records.map(r => r.totalMinutes)),
    avgTotalHours: n ? Number((records.reduce((a, b) => a + b.totalMinutes, 0) / n / 60).toFixed(2)) : null,
    avgDeepMinutes: avg(staged.map(r => r.deepMinutes)),
    avgLightMinutes: avg(staged.map(r => r.lightMinutes)),
    avgScore: avg(scores),
  };
}

function main() {
  const opts = parseArgs(process.argv.slice(2));

  let logDir = opts.fromDir;
  let tempPullRoot = null;
  let deviceSerial = opts.serial || null;

  if (!logDir) {
    deviceSerial = ensureSingleAdbDevice(opts.serial);
    tempPullRoot = opts.keepRaw
      ? path.join(opts.outDir, 'raw_logs')
      : fs.mkdtempSync(path.join(os.tmpdir(), 'mi-health-logs-'));
    console.log(`[1/3] 正在从手机 (${deviceSerial}) 拉取小米运动健康日志...`);
    logDir = pullLogsFromDevice(deviceSerial, tempPullRoot);
  } else {
    console.log(`[1/3] 正在从本地目录读取日志: ${logDir}`);
  }

  try {
    const { byDate, scannedFiles } = collectSleepFromLogDir(logDir);
    const allDates = [...byDate.keys()].sort();

    const todayStr = getLocalDateStr(new Date());
    const startDate = opts.all
      ? (allDates[0] || todayStr)
      : addDays(todayStr, -(opts.days - 1));
    const endDate = opts.all
      ? (allDates[allDates.length - 1] || todayStr)
      : todayStr;

    const filtered = allDates
      .filter(d => opts.all || (d >= startDate && d <= endDate))
      .map(d => byDate.get(d));

    fs.mkdirSync(opts.outDir, { recursive: true });
    const tag = opts.all ? 'all' : `last_${opts.days}d_${startDate}_to_${endDate}`;
    const csvPath = path.join(opts.outDir, `mi_fitness_sleep_${tag}.csv`);
    const jsonPath = path.join(opts.outDir, `mi_fitness_sleep_${tag}.json`);

    const summary = computeSummary(filtered, startDate, endDate);
    fs.writeFileSync(csvPath, buildCsv(filtered), 'utf8');
    fs.writeFileSync(
      jsonPath,
      JSON.stringify({ exportedAt: new Date().toISOString(), deviceSerial, scannedFiles, summary, records: filtered }, null, 2),
      'utf8'
    );

    console.log(`[2/3] 扫描日志文件 ${scannedFiles.length} 个，日志中共有 ${allDates.length} 天睡眠记录` +
      (allDates.length ? ` (${allDates[0]} ~ ${allDates[allDates.length - 1]})` : ''));
    console.log(`[3/3] 已导出区间 ${startDate} ~ ${endDate}：共 ${summary.foundDays} 天有记录，缺失 ${summary.missingDays} 天`);
    if (summary.foundDays > 0) {
      console.log(`      平均睡眠: ${summary.avgTotalMinutes} 分钟 (${summary.avgTotalHours} 小时) | 平均深睡: ${summary.avgDeepMinutes} 分钟 | 平均评分: ${summary.avgScore ?? '-'}`);
    }
    console.log('');
    console.log('日期        入睡 -> 起床                        总时长         深睡   浅睡   评分');
    console.log('-'.repeat(82));
    for (const r of filtered) {
      const span = r.bedtime && r.wakeUpTime
        ? `${r.bedtime.slice(5)} -> ${r.wakeUpTime.slice(5)}`
        : '(无入睡/起床时间明细)     ';
      const hrs = (r.totalMinutes / 60).toFixed(1).padStart(4);
      console.log(
        `${r.date}  ${span.padEnd(30)}  ${String(r.totalMinutes).padStart(3)}m (${hrs}h)  ${String(r.deepMinutes).padStart(3)}m  ${String(r.lightMinutes).padStart(3)}m   ${r.score != null ? String(r.score).padStart(3) : '  -'}`
      );
    }

    if (summary.missingDates.length > 0) {
      console.log('');
      console.log(`缺失日期 (${summary.missingDates.length} 天): ${summary.missingDates.join(', ')}`);
      console.log('说明: 日志仅保存近期且被主页/小组件/详情页查询过的记录；若这些天实际佩戴或监测了睡眠，');
      console.log('      可在手机打开「小米运动健康 -> 睡眠」逐日翻看后重新运行本脚本，或在 App「设置 -> 隐私管理 -> 导出个人数据」导出云端全量 CSV。');
    }

    console.log('');
    console.log(`CSV 已保存: ${csvPath}`);
    console.log(`JSON 已保存: ${jsonPath}`);
  } finally {
    if (tempPullRoot && !opts.keepRaw) {
      fs.rmSync(tempPullRoot, { recursive: true, force: true });
    }
  }
}

try {
  main();
} catch (err) {
  console.error(`错误: ${err.message}`);
  process.exit(1);
}
