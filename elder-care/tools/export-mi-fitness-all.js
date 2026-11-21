#!/usr/bin/env node
/**
 * 全量导出已连接 Android 手机中小米运动健康（com.mi.health）可访问的全部本地历史数据。
 *
 * 数据来源（无需 Root，通过 ADB 拉取应用外部存储日志）：
 *   /sdcard/Android/data/com.mi.health/files/log/
 *
 * 导出内容（按实际存在自动生成 CSV + 汇总 JSON）：
 *   1. daily_summary.csv          每日汇总（步数/距离/卡路里/站立/中高强度/睡眠/心率/压力/活力/训练负荷/耳机聆听/目标）
 *   2. sleep_records.csv          睡眠日报明细（含入睡起床时间、深浅睡、评分、鼾声、分段数）
 *   3. step_details_30min.csv     每 30 分钟步数/距离/卡路里明细
 *   4. calorie_details_hourly.csv 每小时卡路里消耗明细
 *   5. weight_records.csv         体重与 BMI 历史记录
 *   6. sport_category_summary.csv 各运动类型累计统计（次数/总时长/距离/卡路里）
 *   7. cycle_records.csv          生理周期历史记录
 *   8. all_data.json              全部结构化数据与统计摘要
 *
 * 用法：
 *   node elder-care/tools/export-mi-fitness-all.js
 *   node elder-care/tools/export-mi-fitness-all.js --from-dir <本地日志目录>
 *   node elder-care/tools/export-mi-fitness-all.js --serial <adb设备序列号> --out-dir <输出目录>
 */

'use strict';

const fs = require('fs');
const os = require('os');
const path = require('path');
const { execFileSync } = require('child_process');

const REMOTE_LOG_DIR = '/sdcard/Android/data/com.mi.health/files/log';
const DEFAULT_OUT_DIR = path.join(__dirname, 'exports', 'all');
const ADB_BIN = process.env.ADB_PATH || (fs.existsSync('D:\\Android\\Sdk\\platform-tools\\adb.exe') ? 'D:\\Android\\Sdk\\platform-tools\\adb.exe' : 'adb');

function parseArgs(argv) {
  const opts = {
    serial: '',
    fromDir: '',
    outDir: DEFAULT_OUT_DIR,
    keepRaw: false,
    ingestUrl: '',
    token: process.env.INGEST_TOKEN || 'ec_local_dev_token',
    subjectId: process.env.DEFAULT_SUBJECT_ID || 'grandma',
    pushPhone: false,
  };
  for (let i = 0; i < argv.length; i++) {
    const arg = argv[i];
    if (arg === '--serial' && i + 1 < argv.length) {
      opts.serial = argv[++i];
    } else if (arg === '--from-dir' && i + 1 < argv.length) {
      opts.fromDir = argv[++i];
    } else if (arg === '--out-dir' && i + 1 < argv.length) {
      opts.outDir = argv[++i];
    } else if (arg === '--keep-raw') {
      opts.keepRaw = true;
    } else if (arg === '--ingest' && i + 1 < argv.length) {
      opts.ingestUrl = argv[++i];
    } else if (arg === '--token' && i + 1 < argv.length) {
      opts.token = argv[++i];
    } else if (arg === '--subject' && i + 1 < argv.length) {
      opts.subjectId = argv[++i];
    } else if (arg === '--push-phone') {
      opts.pushPhone = true;
    } else if (arg === '--help' || arg === '-h') {
      console.log(`用法:
  node elder-care/tools/export-mi-fitness-all.js [选项]

选项:
  --serial <id>     指定 ADB 设备序列号
  --from-dir <dir>  直接解析本地已有日志目录，不执行 adb pull
  --out-dir <dir>   输出目录（默认: ${DEFAULT_OUT_DIR}）
  --keep-raw        保留拉取的原始日志文件
  --ingest <url>    解析后直接同步填入银龄守护后端（如 http://127.0.0.1:8787/api）
  --token <tok>     上报密钥 x-token（默认读取 INGEST_TOKEN 或 ec_local_dev_token）
  --subject <id>    被看护人档案 ID（默认 grandma）
  --push-phone      将导出的 all_data.json 推送一份到手机 Download 目录，方便手机端直接导入
  -h, --help        显示帮助`);
      process.exit(0);
    } else {
      throw new Error(`未知参数: ${arg}`);
    }
  }
  return opts;
}

function pad2(n) {
  return String(n).padStart(2, '0');
}

function fmtOffset(epochSec, offsetSec = 8 * 3600) {
  const d = new Date((Number(epochSec) + offsetSec) * 1000);
  const date = `${d.getUTCFullYear()}-${pad2(d.getUTCMonth() + 1)}-${pad2(d.getUTCDate())}`;
  const time = `${pad2(d.getUTCHours())}:${pad2(d.getUTCMinutes())}`;
  const sec = pad2(d.getUTCSeconds());
  return {
    date,
    time,
    dateTime: `${date} ${time}`,
    dateTimeSec: `${date} ${time}:${sec}`,
  };
}

function ensureSingleAdbDevice(serial) {
  const out = execFileSync(ADB_BIN, ['devices'], { encoding: 'utf8' });
  const online = out
    .split(/\r?\n/)
    .slice(1)
    .map(l => l.trim())
    .filter(l => l && !l.startsWith('*'))
    .map(l => l.split(/\s+/))
    .filter(parts => parts[1] === 'device')
    .map(parts => parts[0]);
  if (online.length === 0) {
    throw new Error('未检测到处于 device 状态的 ADB 手机，请检查 USB 调试连接。');
  }
  if (serial) {
    if (!online.includes(serial)) throw new Error(`指定设备 ${serial} 未连接，可用: ${online.join(', ')}`);
    return serial;
  }
  if (online.length > 1) {
    throw new Error(`检测到多台设备 (${online.join(', ')})，请用 --serial 指定。`);
  }
  return online[0];
}

function pullLogsFromDevice(serial, destDir) {
  fs.mkdirSync(destDir, { recursive: true });
  execFileSync(ADB_BIN, ['-s', serial, 'pull', REMOTE_LOG_DIR, destDir], {
    encoding: 'utf8',
    stdio: ['ignore', 'pipe', 'pipe'],
  });
  const sub = path.join(destDir, 'log');
  return fs.existsSync(sub) ? sub : destDir;
}

function csvCell(val) {
  if (val === null || val === undefined) return '';
  const s = String(val);
  return /[",\r\n]/.test(s) ? `"${s.replace(/"/g, '""')}"` : s;
}

function writeCsv(filePath, headers, rows) {
  const lines = [headers.map(csvCell).join(',')];
  for (const r of rows) {
    lines.push(r.map(csvCell).join(','));
  }
  fs.writeFileSync(filePath, '\uFEFF' + lines.join('\r\n') + '\r\n', 'utf8');
}

function numProp(str, key) {
  const m = str.match(new RegExp(`\\b${key}\\s*=\\s*(-?\\d+(?:\\.\\d+)?)`));
  return m ? Number(m[1]) : null;
}

function strProp(str, key) {
  const m = str.match(new RegExp(`\\b${key}\\s*=\\s*'?([^',})]+)'?`));
  return m && m[1] !== 'null' ? m[1].trim() : null;
}

function parseSleepFromDailyReport(line, filename) {
  const m = line.match(
    /^(\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}\.\d+)\|[^|]*\|[^|]*\|[^|]*\|\[DailyReportDao\] >> queryDailyReportEntitySync: dataType = SLEEP, time = (\d+), entity = FitnessDailyReportEntity\(.*?value='(\{.*?\})'/
  );
  if (!m) return null;
  let val;
  try {
    val = JSON.parse(m[3]);
  } catch {
    return null;
  }
  const totalMin = Number(val.total_duration || 0);
  if (totalMin <= 0) return null;

  const offsetSec = Number.isFinite(Number(val.zone_offset)) ? Number(val.zone_offset) : 8 * 3600;
  const date = fmtOffset(Number(m[2]), offsetSec).date;
  const segments = (Array.isArray(val.segment_details) ? val.segment_details : [])
    .slice()
    .sort((a, b) => (a.bedtime || 0) - (b.bedtime || 0));
  const mainSeg = segments.reduce((best, cur) => (!best || (cur.duration || 0) > (best.duration || 0) ? cur : best), null);
  const firstBed = segments.length ? Number(segments[0].bedtime || 0) : 0;
  const lastWake = segments.length ? Number(segments[segments.length - 1].wake_up_time || 0) : 0;

  return {
    date,
    bedtime: firstBed ? fmtOffset(firstBed, offsetSec).dateTime : null,
    wakeUpTime: lastWake ? fmtOffset(lastWake, offsetSec).dateTime : null,
    totalMinutes: totalMin,
    deepMinutes: Number(val.sleep_deep_duration ?? 0),
    lightMinutes: Number(val.sleep_light_duration ?? 0),
    remMinutes: val.sleep_rem_duration != null ? Number(val.sleep_rem_duration) : null,
    awakeMinutes: Number(val.sleep_awake_duration ?? 0),
    score: val.sleep_score != null ? Number(val.sleep_score) : null,
    outperformedPercent: val.sleep_score_outperformed_percent != null ? Number(val.sleep_score_outperformed_percent) : null,
    snoreSeconds: mainSeg && mainSeg.total_snore_time != null ? Number(mainSeg.total_snore_time) : null,
    segmentCount: segments.length,
    sources: Array.isArray(val.sidList) ? val.sidList : [],
    logFile: filename,
    logTimestamp: m[1],
    hasSegmentDetails: segments.length > 0,
  };
}

function parseSleepFromAllDayReport(line, filename) {
  const tsMatch = line.match(/^(\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}\.\d+)\|/);
  const bodyMatch = line.match(/AllDaySleepReport\{([^}]+)\}/);
  if (!bodyMatch) return null;
  const body = bodyMatch[1];
  const totalMin = numProp(body, 'totalDuration');
  if (!totalMin || totalMin <= 0) return null;
  const timeSec = numProp(body, 'time');
  const dateStr = body.match(/timestamp\s*=\s*(\d{4}-\d{2}-\d{2})/);
  const date = dateStr ? dateStr[1] : (timeSec ? fmtOffset(timeSec).date : null);
  if (!date) return null;

  return {
    date,
    bedtime: null,
    wakeUpTime: null,
    totalMinutes: totalMin,
    deepMinutes: numProp(body, 'deepDuration') ?? 0,
    lightMinutes: numProp(body, 'lightDuration') ?? 0,
    remMinutes: numProp(body, 'remDuration'),
    awakeMinutes: numProp(body, 'awakeDuration') ?? 0,
    score: numProp(body, 'score'),
    outperformedPercent: numProp(body, 'scoreOutperformedPercent'),
    snoreSeconds: null,
    segmentCount: numProp(body, 'segmentList\\.size') ?? 0,
    sources: [],
    logFile: filename,
    logTimestamp: tsMatch ? tsMatch[1] : '',
    hasSegmentDetails: false,
  };
}

function pickBetterSleep(existing, candidate) {
  if (!existing) return candidate;
  if (candidate.hasSegmentDetails && !existing.hasSegmentDetails) return candidate;
  if (!candidate.hasSegmentDetails && existing.hasSegmentDetails) return existing;
  if (candidate.totalMinutes !== existing.totalMinutes) {
    return candidate.totalMinutes > existing.totalMinutes ? candidate : existing;
  }
  return candidate.logTimestamp > existing.logTimestamp ? candidate : existing;
}

function collectAllData(logDir) {
  const files = fs.readdirSync(logDir)
    .filter(f => f.startsWith('XiaomiFit.') && (f.endsWith('.log') || /\.log\.bak\.\d+$/.test(f)))
    .sort();

  const sleepByDate = new Map();
  const stepsByDate = new Map();
  const stepDetailsMap = new Map(); // "YYYY-MM-DD HH:MM" -> record
  const caloriesByDate = new Map();
  const calorieDetailsMap = new Map(); // "YYYY-MM-DD HH:MM" -> record
  const standByDate = new Map();
  const strengthByDate = new Map();
  const hrByDate = new Map();
  const stressByDate = new Map();
  const hearingByDate = new Map();
  const trainingLoadByDate = new Map();
  const vitalityByDate = new Map();
  const goalsByDate = new Map();
  const weightMap = new Map(); // epoch -> record
  const sportSummaryMap = new Map(); // category -> summary
  const cycleMap = new Map(); // start~end -> record

  const getDailyGoalBucket = date => {
    if (!goalsByDate.has(date)) goalsByDate.set(date, {});
    return goalsByDate.get(date);
  };

  for (const fn of files) {
    const fullPath = path.join(logDir, fn);
    if (!fs.statSync(fullPath).isFile()) continue;
    const lines = fs.readFileSync(fullPath, 'utf8').split(/\r?\n/);

    for (const line of lines) {
      if (!line) continue;

      // 1. 睡眠 (DailyReportDao JSON & AllDaySleepReport)
      if (line.includes('queryDailyReportEntitySync: dataType = SLEEP')) {
        const rec = parseSleepFromDailyReport(line, fn);
        if (rec) sleepByDate.set(rec.date, pickBetterSleep(sleepByDate.get(rec.date), rec));
      } else if (line.includes('AllDaySleepReport{')) {
        const rec = parseSleepFromAllDayReport(line, fn);
        if (rec) sleepByDate.set(rec.date, pickBetterSleep(sleepByDate.get(rec.date), rec));
      }

      // 2. 步数 (DailyStepReport)
      if (line.includes('DailyStepReport(')) {
        const idx = line.indexOf('DailyStepReport(');
        const body = line.slice(idx);
        const t = numProp(body, 'time');
        const steps = numProp(body, 'steps');
        if (t && steps != null && steps > 0) {
          const date = fmtOffset(t).date;
          const dist = numProp(body, 'distance') ?? 0;
          const cal = numProp(body, 'calories') ?? 0;
          const cur = stepsByDate.get(date);
          if (!cur || steps >= cur.steps) {
            stepsByDate.set(date, { date, steps, distanceMeters: dist, calories: cal, logFile: fn });
          }
          const re = /StepRecord\{time = (\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}), steps = (\d+), distance = (\d+), calories = (\d+)\}/g;
          let rm;
          while ((rm = re.exec(body)) !== null) {
            const dt = rm[1].slice(0, 16);
            const rec = {
              dateTime: dt,
              date: dt.slice(0, 10),
              steps: Number(rm[2]),
              distanceMeters: Number(rm[3]),
              calories: Number(rm[4]),
            };
            const prev = stepDetailsMap.get(dt);
            if (!prev || rec.steps > prev.steps) stepDetailsMap.set(dt, rec);
          }
        }
      }

      // 3. 卡路里 (DailyCalorieReport)
      if (line.includes('DailyCalorieReport(')) {
        const body = line.slice(line.indexOf('DailyCalorieReport('));
        const t = numProp(body, 'time');
        const cal = numProp(body, 'calories');
        if (t && cal != null && cal > 0) {
          const date = fmtOffset(t).date;
          const cur = caloriesByDate.get(date);
          if (!cur || cal >= cur.calories) {
            caloriesByDate.set(date, { date, calories: cal, logFile: fn });
          }
          const re = /CalorieRecord\(time=(\d+), calories=(\d+)\)/g;
          let rm;
          while ((rm = re.exec(body)) !== null) {
            const dt = fmtOffset(Number(rm[1])).dateTime;
            const c = Number(rm[2]);
            const prev = calorieDetailsMap.get(dt);
            if (!prev || c > prev.calories) {
              calorieDetailsMap.set(dt, { dateTime: dt, date: dt.slice(0, 10), calories: c });
            }
          }
        }
      }

      // 4. 有效站立 (DailyStandReport)
      if (line.includes('DailyStandReport(')) {
        const body = line.slice(line.indexOf('DailyStandReport('));
        const t = numProp(body, 'time');
        const count = numProp(body, 'standCount');
        if (t && count != null && count > 0) {
          const date = fmtOffset(t).date;
          const cur = standByDate.get(date);
          if (!cur || count > cur.standCount) {
            standByDate.set(date, { date, standCount: count, logFile: fn });
          }
        }
      }

      // 5. 中高强度活动 (DailyMHStrengthReport)
      if (line.includes('DailyMHStrengthReport(')) {
        const body = line.slice(line.indexOf('DailyMHStrengthReport('));
        const t = numProp(body, 'time');
        const dur = numProp(body, 'duration');
        if (t && dur != null && dur > 0) {
          const date = fmtOffset(t).date;
          const cur = strengthByDate.get(date);
          if (!cur || dur > cur.durationMinutes) {
            strengthByDate.set(date, { date, durationMinutes: dur, logFile: fn });
          }
        }
      }

      // 6. 心率 (DailyHrReport - 注: 日志内数值为实际 bpm * 5)
      if (line.includes('DailyHrReport(') && !line.includes('avgHr=0,')) {
        const body = line.slice(line.indexOf('DailyHrReport('));
        const t = numProp(body, 'time');
        const avgHrRaw = numProp(body, 'avgHr');
        if (t && avgHrRaw && avgHrRaw > 0) {
          const date = fmtOffset(t).date;
          const restRaw = numProp(body, 'restHr');
          const maxRaw = numProp(body, 'maxHr');
          const minRaw = numProp(body, 'minHr');
          const latestM = body.match(/HrItem\(sid=([^,]+), time=(\d+), hr=(\d+)\)/);
          hrByDate.set(date, {
            date,
            restHrRaw: restRaw,
            avgHrRaw,
            maxHrRaw: maxRaw,
            minHrRaw: minRaw,
            restHrBpm: restRaw != null ? Math.round(restRaw / 5) : null,
            avgHrBpm: Math.round(avgHrRaw / 5),
            maxHrBpm: maxRaw != null ? Math.round(maxRaw / 5) : null,
            minHrBpm: minRaw != null ? Math.round(minRaw / 5) : null,
            latestTime: latestM ? fmtOffset(Number(latestM[2])).dateTime : null,
            latestHrBpm: latestM ? Math.round(Number(latestM[3]) / 5) : null,
            sid: latestM ? latestM[1] : null,
            note: '日志原文数值为 bpm*5，已换算为 bpm',
            logFile: fn,
          });
        }
      }

      // 7. 压力 (DailyStressReport)
      if (line.includes('DailyStressReport(') && !line.includes('avgStress=0,')) {
        const body = line.slice(line.indexOf('DailyStressReport('));
        const t = numProp(body, 'time');
        const avgStress = numProp(body, 'avgStress');
        if (t && avgStress && avgStress > 0) {
          const date = fmtOffset(t).date;
          stressByDate.set(date, {
            date,
            avgStress,
            maxStress: numProp(body, 'maxStress'),
            minStress: numProp(body, 'minStress'),
            sid: strProp(body, 'sid'),
            logFile: fn,
          });
        }
      }

      // 8. 体重 (DailyWeightReport -> weightRecordList)
      if (line.includes('DailyWeightReport(') && !line.includes('weightRecordList=null')) {
        const body = line.slice(line.indexOf('DailyWeightReport('));
        const re = /WeightItem\(time=(\d+), sid=([^,]+), weight=([0-9.]+)(?:, bmi=([0-9.]+))?\)/g;
        let wm;
        while ((wm = re.exec(body)) !== null) {
          const epoch = Number(wm[1]);
          weightMap.set(epoch, {
            epoch,
            dateTime: fmtOffset(epoch).dateTimeSec,
            date: fmtOffset(epoch).date,
            weightKg: Number(wm[3]),
            bmi: wm[4] != null ? Number(Number(wm[4]).toFixed(2)) : null,
            sid: wm[2].trim(),
            logFile: fn,
          });
        }
      }

      // 9. 耳机聆听健康 (DailyHearingReport)
      if (line.includes('DailyHearingReport(')) {
        const body = line.slice(line.indexOf('DailyHearingReport('));
        const t = numProp(body, 'time');
        const dur = numProp(body, 'totalDuration');
        if (t && dur != null && dur > 0) {
          const date = fmtOffset(t).date;
          const highDur = numProp(body, 'highDuration') ?? 0;
          const cur = hearingByDate.get(date);
          if (!cur || dur > cur.totalDurationSec) {
            hearingByDate.set(date, { date, totalDurationSec: dur, highDurationSec: highDur, logFile: fn });
          }
        }
      }

      // 10. 训练负荷 (DailyTrainingLoadReport)
      if (line.includes('DailyTrainingLoadReport(')) {
        const body = line.slice(line.indexOf('DailyTrainingLoadReport('));
        const t = numProp(body, 'time');
        const wtlSum = numProp(body, 'wtlSum');
        const curTL = numProp(body, 'currentDayTL');
        if (t && ((wtlSum && wtlSum > 0) || (curTL && curTL > 0))) {
          const date = fmtOffset(t).date;
          const cur = trainingLoadByDate.get(date);
          if (!cur || (curTL || 0) >= (cur.currentDayTL || 0)) {
            trainingLoadByDate.set(date, {
              date,
              currentDayTL: curTL,
              wtlSum,
              sid: strProp(body, 'sid'),
              logFile: fn,
            });
          }
        }
      }

      // 11. 活力指标 (DailyVitalityReport)
      if (line.includes('DailyVitalityReport(') && !line.includes('latestVitality=null')) {
        const body = line.slice(line.indexOf('DailyVitalityReport('));
        const vm = body.match(/VitalityItem\(time=(\d+), lowVitality=(\d+), mediumVitality=(\d+), highVitality=(\d+), totalVitality=(\d+), activityType=(\d+), activityDuration=(\d+)\)/);
        if (vm) {
          const date = fmtOffset(Number(vm[1])).date;
          const totalVitality = Number(vm[5]);
          const cur = vitalityByDate.get(date);
          if (!cur || totalVitality >= cur.totalVitality) {
            vitalityByDate.set(date, {
              date,
              totalVitality,
              lowVitality: Number(vm[2]),
              mediumVitality: Number(vm[3]),
              highVitality: Number(vm[4]),
              activityType: Number(vm[6]),
              activityDurationMin: Number(vm[7]),
              logFile: fn,
            });
          }
        }
      }

      // 12. 每日彩虹目标达成 (DailyGoalReport)
      if (line.includes('DailyGoalReport(') && !line.includes('goals=[]')) {
        const body = line.slice(line.indexOf('DailyGoalReport('));
        const t = numProp(body, 'time');
        if (t) {
          const date = fmtOffset(t).date;
          const bucket = getDailyGoalBucket(date);
          const re = /GoalItem\(type=\d+, type=([a-z_]+), goal=(\d+), achieved=(\d+)\)/g;
          let gm;
          while ((gm = re.exec(body)) !== null) {
            const gType = gm[1];
            const goal = Number(gm[2]);
            const achieved = Number(gm[3]);
            if (!bucket[gType] || achieved >= bucket[gType].achieved) {
              bucket[gType] = { goal, achieved };
            }
          }
        }
      }

      // 13. 运动类型累计汇总 (SportSummaryRes)
      if (line.includes('SportSummaryRes{')) {
        const re = /SportSummary\{key=SummaryKey\{category='([^']+)'\}, info=SummaryData\{total_duration=(\d+), total_count=(\d+), total_accessory_count=(\d+), total_distance=(\d+), total_calorie=(\d+), max_duration=MaxData\{key=MaxKey\{, time=(\d+)\}\}, max_distance=(?:null|MaxData\{key=MaxKey\{, time=\d+\}\}), max_calorie=MaxData\{key=MaxKey\{, time=(\d+)\}\}/g;
        let sm;
        while ((sm = re.exec(line)) !== null) {
          const cat = sm[1];
          sportSummaryMap.set(cat, {
            category: cat,
            totalCount: Number(sm[3]),
            totalDurationSec: Number(sm[2]),
            totalDurationMin: Number((Number(sm[2]) / 60).toFixed(1)),
            totalDistanceMeters: Number(sm[5]),
            totalCalories: Number(sm[6]),
            maxDurationRecordDate: fmtOffset(Number(sm[7])).dateTime,
            maxCalorieRecordDate: fmtOffset(Number(sm[8])).dateTime,
            logFile: fn,
          });
        }
      }

      // 14. 生理周期 (CurseRecordEntity)
      if (line.includes('CurseRecordEntity(')) {
        const cm = line.match(/CurseRecordEntity\(startSec0TZ=(\d{4}-\d{2}-\d{2}) endSec0TZ=(\d{4}-\d{2}-\d{2}), interval=(-?\d+), id=\d+\s*, updateTime=([^)]+)\)/);
        if (cm) {
          const key = `${cm[1]}~${cm[2]}`;
          const startMs = Date.parse(cm[1] + 'T00:00:00Z');
          const endMs = Date.parse(cm[2] + 'T00:00:00Z');
          const durationDays = Math.round((endMs - startMs) / 86400000) + 1;
          cycleMap.set(key, {
            startDate: cm[1],
            endDate: cm[2],
            durationDays,
            updateTime: cm[4].trim(),
          });
        }
      }
    }
  }

  // 合并所有日期形成 daily_summary
  const allDates = new Set([
    ...sleepByDate.keys(),
    ...stepsByDate.keys(),
    ...caloriesByDate.keys(),
    ...standByDate.keys(),
    ...strengthByDate.keys(),
    ...hrByDate.keys(),
    ...stressByDate.keys(),
    ...hearingByDate.keys(),
    ...trainingLoadByDate.keys(),
    ...vitalityByDate.keys(),
    ...goalsByDate.keys(),
  ]);

  const maxDefined = (a, b) => (a != null && b != null ? Math.max(a, b) : (a ?? b ?? null));

  const dailySummary = [...allDates].sort().map(date => {
    const sl = sleepByDate.get(date);
    const st = stepsByDate.get(date);
    const ca = caloriesByDate.get(date);
    const sd = standByDate.get(date);
    const mh = strengthByDate.get(date);
    const hr = hrByDate.get(date);
    const sr = stressByDate.get(date);
    const he = hearingByDate.get(date);
    const tl = trainingLoadByDate.get(date);
    const vi = vitalityByDate.get(date);
    const gl = goalsByDate.get(date) || {};

    const steps = maxDefined(st?.steps, gl.step?.achieved);
    const calories = maxDefined(ca?.calories, gl.calorie?.achieved);
    const mhMinutes = maxDefined(mh?.durationMinutes, gl.mh_strength?.achieved);
    const standCount = maxDefined(sd?.standCount, gl.valid_stand?.achieved);
    const goalSummary = Object.entries(gl)
      .map(([k, v]) => `${k}:${v.achieved}/${v.goal}`)
      .join('; ');

    return {
      date,
      steps,
      distanceMeters: st?.distanceMeters ?? null,
      calories,
      standCount,
      mhStrengthMinutes: mhMinutes,
      sleepTotalMinutes: sl?.totalMinutes ?? null,
      sleepBedtime: sl?.bedtime ?? null,
      sleepWakeUpTime: sl?.wakeUpTime ?? null,
      sleepDeepMinutes: sl?.deepMinutes ?? null,
      sleepLightMinutes: sl?.lightMinutes ?? null,
      sleepAwakeMinutes: sl?.awakeMinutes ?? null,
      sleepScore: sl?.score ?? null,
      sleepSnoreSeconds: sl?.snoreSeconds ?? null,
      restHrBpm: hr?.restHrBpm ?? null,
      avgHrBpm: hr?.avgHrBpm ?? null,
      maxHrBpm: hr?.maxHrBpm ?? null,
      minHrBpm: hr?.minHrBpm ?? null,
      avgStress: sr?.avgStress ?? null,
      maxStress: sr?.maxStress ?? null,
      minStress: sr?.minStress ?? null,
      vitalityTotal: vi?.totalVitality ?? null,
      vitalityActivityMin: vi?.activityDurationMin ?? null,
      dayTrainingLoad: tl?.currentDayTL ?? null,
      weeklyTrainingLoadSum: tl?.wtlSum ?? null,
      hearingDurationSec: he?.totalDurationSec ?? null,
      hearingHighDurationSec: he?.highDurationSec ?? null,
      goals: goalSummary || null,
    };
  });

  return {
    scannedFiles: files,
    dailySummary,
    sleep: [...sleepByDate.values()].sort((a, b) => a.date.localeCompare(b.date)),
    stepDetails: [...stepDetailsMap.values()].sort((a, b) => a.dateTime.localeCompare(b.dateTime)),
    calorieDetails: [...calorieDetailsMap.values()].sort((a, b) => a.dateTime.localeCompare(b.dateTime)),
    weightRecords: [...weightMap.values()].sort((a, b) => a.epoch - b.epoch),
    sportSummaries: [...sportSummaryMap.values()].sort((a, b) => a.category.localeCompare(b.category)),
    cycleRecords: [...cycleMap.values()].sort((a, b) => a.startDate.localeCompare(b.startDate)),
    hr: [...hrByDate.values()].sort((a, b) => a.date.localeCompare(b.date)),
    stress: [...stressByDate.values()].sort((a, b) => a.date.localeCompare(b.date)),
    hearing: [...hearingByDate.values()].sort((a, b) => a.date.localeCompare(b.date)),
    trainingLoad: [...trainingLoadByDate.values()].sort((a, b) => a.date.localeCompare(b.date)),
    vitality: [...vitalityByDate.values()].sort((a, b) => a.date.localeCompare(b.date)),
  };
}

/**
 * 将解析出的小米运动健康结构化数据转换为银龄守护标准 Sample 数组（契约与后端 POST /ingest 完全一致）。
 */
function toElderCareSamples(data, nowMs = Date.now()) {
  const cnToIso = (dtStr, fallbackDate, h, m) => {
    let ms;
    if (dtStr && /^\d{4}-\d{2}-\d{2} \d{2}:\d{2}/.test(dtStr)) {
      ms = Date.parse(dtStr.slice(0, 16).replace(' ', 'T') + ':00+08:00');
    } else {
      ms = Date.parse(`${fallbackDate}T${pad2(h)}:${pad2(m)}:00+08:00`);
    }
    if (!Number.isFinite(ms)) ms = nowMs;
    return new Date(Math.min(ms, nowMs)).toISOString();
  };

  const merged = new Map();
  const put = (metric, ts, value) => {
    if (typeof value !== 'number' || !Number.isFinite(value) || value <= 0) return;
    merged.set(`${metric}_${ts}`, { metric, ts, value, source: 'mi_fitness' });
  };

  for (const d of data.dailySummary || []) {
    const endIso = cnToIso(null, d.date, 23, 59);
    if (d.steps > 0) put('steps', endIso, d.steps);
    if (d.distanceMeters > 0) put('distance', endIso, Math.round((d.distanceMeters / 1000) * 10) / 10);
    if (d.calories > 0) put('total_calories', endIso, d.calories);
    if (d.sleepTotalMinutes > 0) {
      const sleepIso = cnToIso(d.sleepWakeUpTime, d.date, 8, 0);
      put('sleep_duration', sleepIso, Math.round((d.sleepTotalMinutes / 60) * 100) / 100);
    }
    if (d.restHrBpm > 0) put('resting_heart_rate', cnToIso(null, d.date, 8, 0), d.restHrBpm);
    if (d.avgHrBpm > 0) put('heart_rate', cnToIso(null, d.date, 12, 0), d.avgHrBpm);
  }

  for (const h of data.hr || []) {
    if (h.latestHrBpm > 0 && h.latestTime) {
      put('heart_rate', cnToIso(h.latestTime, h.date, 12, 0), h.latestHrBpm);
    }
  }

  for (const w of data.weightRecords || []) {
    if (w.epoch > 0 && w.weightKg > 0) {
      const ts = new Date(Math.min(w.epoch * 1000, nowMs)).toISOString();
      put('weight', ts, w.weightKg);
    }
  }

  return [...merged.values()].sort((a, b) => (a.ts < b.ts ? -1 : a.ts > b.ts ? 1 : 0));
}

async function main() {
  const opts = parseArgs(process.argv.slice(2));
  let logDir = opts.fromDir;
  let tempRoot = null;
  let deviceSerial = opts.serial || null;

  if (!logDir) {
    deviceSerial = ensureSingleAdbDevice(opts.serial);
    tempRoot = opts.keepRaw
      ? path.join(opts.outDir, 'raw_logs')
      : fs.mkdtempSync(path.join(os.tmpdir(), 'mi-health-all-'));
    console.log(`[1/3] 正在从手机 (${deviceSerial}) 拉取小米运动健康日志...`);
    logDir = pullLogsFromDevice(deviceSerial, tempRoot);
  } else {
    console.log(`[1/3] 正在读取本地日志目录: ${logDir}`);
  }

  try {
    const data = collectAllData(logDir);
    fs.mkdirSync(opts.outDir, { recursive: true });

    writeCsv(
      path.join(opts.outDir, 'daily_summary.csv'),
      [
        '日期', '步数', '距离(米)', '消耗卡路里(kcal)', '有效站立(次)', '中高强度(分钟)',
        '总睡眠(分钟)', '入睡时间', '起床时间', '深睡(分钟)', '浅睡(分钟)', '清醒(分钟)', '睡眠评分', '鼾声(秒)',
        '静息心率(bpm)', '平均心率(bpm)', '最高心率(bpm)', '最低心率(bpm)',
        '平均压力', '最高压力', '最低压力', '活力值', '活力活动时长(分钟)',
        '当日训练负荷', '周训练负荷', '耳机聆听(秒)', '高音量(秒)', '每日目标达成',
      ],
      data.dailySummary.map(d => [
        d.date, d.steps, d.distanceMeters, d.calories, d.standCount, d.mhStrengthMinutes,
        d.sleepTotalMinutes, d.sleepBedtime, d.sleepWakeUpTime, d.sleepDeepMinutes, d.sleepLightMinutes,
        d.sleepAwakeMinutes, d.sleepScore, d.sleepSnoreSeconds,
        d.restHrBpm, d.avgHrBpm, d.maxHrBpm, d.minHrBpm,
        d.avgStress, d.maxStress, d.minStress, d.vitalityTotal, d.vitalityActivityMin,
        d.dayTrainingLoad, d.weeklyTrainingLoadSum, d.hearingDurationSec, d.hearingHighDurationSec, d.goals,
      ])
    );

    writeCsv(
      path.join(opts.outDir, 'sleep_records.csv'),
      ['日期', '入睡时间', '起床时间', '总睡眠(分钟)', '总睡眠(小时)', '深睡(分钟)', '浅睡(分钟)', 'REM(分钟)', '清醒(分钟)', '睡眠评分', '击败比例(%)', '鼾声时长(秒)', '分段数', '数据源', '日志来源'],
      data.sleep.map(r => [
        r.date, r.bedtime, r.wakeUpTime, r.totalMinutes, (r.totalMinutes / 60).toFixed(2),
        r.deepMinutes, r.lightMinutes, r.remMinutes, r.awakeMinutes, r.score, r.outperformedPercent,
        r.snoreSeconds, r.segmentCount, r.sources.join(';'), r.logFile,
      ])
    );

    writeCsv(
      path.join(opts.outDir, 'step_details_30min.csv'),
      ['时间', '日期', '步数', '距离(米)', '卡路里(kcal)'],
      data.stepDetails.map(r => [r.dateTime, r.date, r.steps, r.distanceMeters, r.calories])
    );

    writeCsv(
      path.join(opts.outDir, 'calorie_details_hourly.csv'),
      ['时间', '日期', '卡路里(kcal)'],
      data.calorieDetails.map(r => [r.dateTime, r.date, r.calories])
    );

    writeCsv(
      path.join(opts.outDir, 'weight_records.csv'),
      ['时间', '日期', '体重(kg)', 'BMI', '数据源'],
      data.weightRecords.map(r => [r.dateTime, r.date, r.weightKg, r.bmi, r.sid])
    );

    writeCsv(
      path.join(opts.outDir, 'sport_category_summary.csv'),
      ['运动类型', '累计次数', '累计时长(秒)', '累计时长(分钟)', '累计距离(米)', '累计消耗(kcal)', '最长单次时间', '最高消耗时间'],
      data.sportSummaries.map(r => [
        r.category, r.totalCount, r.totalDurationSec, r.totalDurationMin,
        r.totalDistanceMeters, r.totalCalories, r.maxDurationRecordDate, r.maxCalorieRecordDate,
      ])
    );

    writeCsv(
      path.join(opts.outDir, 'cycle_records.csv'),
      ['开始日期', '结束日期', '持续天数', '更新时间'],
      data.cycleRecords.map(r => [r.startDate, r.endDate, r.durationDays, r.updateTime])
    );

    const jsonPath = path.join(opts.outDir, 'all_data.json');
    fs.writeFileSync(
      jsonPath,
      JSON.stringify({ exportedAt: new Date().toISOString(), deviceSerial, ...data }, null, 2),
      'utf8'
    );

    console.log(`[2/3] 扫描日志文件 ${data.scannedFiles.length} 个，导出完成到: ${opts.outDir}`);
    console.log('[3/3] 各类别导出条数汇总:');
    console.log(`  - daily_summary.csv          : ${data.dailySummary.length} 天` +
      (data.dailySummary.length ? ` (${data.dailySummary[0].date} ~ ${data.dailySummary[data.dailySummary.length - 1].date})` : ''));
    console.log(`  - sleep_records.csv          : ${data.sleep.length} 天`);
    console.log(`  - step_details_30min.csv     : ${data.stepDetails.length} 条 30 分钟步数分段`);
    console.log(`  - calorie_details_hourly.csv : ${data.calorieDetails.length} 条小时卡路里分段`);
    console.log(`  - weight_records.csv         : ${data.weightRecords.length} 条体重/BMI 记录`);
    console.log(`  - sport_category_summary.csv : ${data.sportSummaries.length} 类运动累计统计`);
    console.log(`  - cycle_records.csv          : ${data.cycleRecords.length} 个周期记录`);
    console.log(`  - 心率/压力/活力/负荷/聆听   : 心率 ${data.hr.length} 天 | 压力 ${data.stress.length} 天 | 活力 ${data.vitality.length} 天 | 训练负荷 ${data.trainingLoad.length} 天 | 聆听 ${data.hearing.length} 天`);
    console.log(`  - all_data.json              : 全量结构化 JSON`);

    if (opts.pushPhone && deviceSerial) {
      const remoteJson = '/sdcard/Download/mi_fitness_all_data.json';
      execFileSync(ADB_BIN, ['-s', deviceSerial, 'push', jsonPath, remoteJson], {
        encoding: 'utf8',
        stdio: ['ignore', 'pipe', 'pipe'],
      });
      console.log(`[附加] 已将导出文件推送至手机: ${remoteJson}（可在手机「守护」App 内直接点导入）`);
    }

    if (opts.ingestUrl) {
      const samples = toElderCareSamples(data);
      const hcLatestTs = samples.length ? samples[samples.length - 1].ts : null;
      const endpoint = opts.ingestUrl.replace(/\/$/, '') + '/ingest';
      console.log(`[同步] 正在将 ${samples.length} 条小米运动健康样本写入银龄守护 (${endpoint}, subject=${opts.subjectId})...`);
      const resp = await fetch(endpoint, {
        method: 'POST',
        headers: {
          'Content-Type': 'application/json; charset=utf-8',
          'x-token': opts.token,
        },
        body: JSON.stringify({
          subjectId: opts.subjectId,
          samples,
          device: hcLatestTs ? { hcLatestTs } : undefined,
        }),
      });
      const resJson = await resp.json();
      if (!resp.ok || !resJson.ok) {
        throw new Error(`写入后端失败 (${resp.status}): ${JSON.stringify(resJson)}`);
      }
      console.log(`[同步完成] 新增 ${resJson.saved} 条，幂等跳过 ${resJson.skipped} 条，触发提醒 ${(resJson.alerts || []).length} 条`);
    }
  } finally {
    if (tempRoot && !opts.keepRaw) {
      fs.rmSync(tempRoot, { recursive: true, force: true });
    }
  }
}

if (require.main === module) {
  main().catch(err => {
    console.error(`错误: ${err.message}`);
    process.exit(1);
  });
}

module.exports = { collectAllData, toElderCareSamples };
