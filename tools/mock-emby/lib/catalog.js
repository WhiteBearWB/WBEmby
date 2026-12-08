'use strict';
// Mock Emby 数据目录：纯数据，不触碰文件系统。
// 所有 Id 均为 32 位小写 hex（md5），与 Emby 的 Id 形状一致。
const crypto = require('crypto');

const md5 = (s) => crypto.createHash('md5').update(s).digest('hex');

const TICKS = 10000000;                       // 1 tick = 100ns
const MOVIE_TICKS = 45 * 60 * TICKS;          // 45 分钟
const EPISODE_TICKS = 24 * 60 * TICKS;        // 24 分钟
const MEDIA_TICKS = 30 * TICKS;               // 实际 sample.mp4 时长 30 秒

const SERVER_ID = md5('whitebear-mock-emby-server');
const TOKEN = 'mock-token-123';
const PASSWORD = '123456';
const PASSWORD_MD5 = md5(PASSWORD);

const USER = {
  Id: 'u1',
  Name: 'mock',
  ServerId: SERVER_ID,
  PrimaryImageTag: md5('user-u1-avatar'),
  HasPassword: true,
  HasConfiguredPassword: true,
  HasConfiguredEasyPassword: false,
  EnableAutoLogin: false,
  LastLoginDate: '2024-06-01T10:00:00.0000000Z',
  LastActivityDate: '2024-06-01T10:00:00.0000000Z',
  Configuration: {
    PlayDefaultAudioTrack: true,
    SubtitleLanguagePreference: 'chi',
    DisplayMissingEpisodes: true,
    GroupedFolders: [],
    SubtitleMode: 'Smart',
    DisplayCollectionsView: false,
    EnableLocalPassword: false,
    OrderedViews: [],
    LatestItemsExcludes: [],
    MyMediaExcludes: [],
    HidePlayedInLatest: false,
    RememberAudioSelections: true,
    RememberSubtitleSelections: true,
    EnableNextEpisodeAutoPlay: true
  },
  Policy: {
    IsAdministrator: true,
    IsHidden: false,
    IsDisabled: false,
    EnableRemoteControlOfOtherUsers: true,
    EnableSharedDeviceControl: true,
    EnableRemoteAccess: true,
    EnableLiveTvManagement: true,
    EnableAllFolders: true,
    EnabledFolders: [],
    EnableContentDownloading: true,
    EnableSyncTranscoding: true,
    EnableMediaPlayback: true,
    EnableAudioPlaybackTranscoding: true,
    EnableVideoPlaybackTranscoding: true,
    EnablePlaybackRemuxing: true,
    ForceRemoteSourceTranscoding: false,
    EnablePublicSharing: true,
    InvalidLoginAttemptCount: 0,
    LoginAttemptsBeforeLockout: -1,
    MaxActiveSessions: 0
  },
  AccessSchedules: [],
  BlockedChannels: [],
  RowVersion: 1
};

const LIBRARIES = [
  { Id: md5('lib-movies'), Name: '电影', CollectionType: 'movies', key: 'lib-movies' },
  { Id: md5('lib-tv'), Name: '剧集', CollectionType: 'tvshows', key: 'lib-tv' },
  { Id: md5('lib-anime'), Name: '动漫', CollectionType: 'tvshows', key: 'lib-anime' }
];

const MOVIE_SEED = [
  ['星际穿越', 2014, 'PG-13', 8.6, ['科幻', '冒险']],
  ['盗梦空间', 2010, 'PG-13', 9.3, ['科幻', '悬疑']],
  ['千与千寻', 2001, 'G', 9.4, ['动画', '奇幻']],
  ['肖申克的救赎', 1994, 'R', 9.7, ['剧情', '犯罪']],
  ['霸王别姬', 1993, 'PG-13', 9.6, ['剧情', '爱情']],
  ['阿甘正传', 1994, 'PG-13', 9.5, ['剧情', '喜剧']],
  ['泰坦尼克号', 1997, 'PG-13', 9.4, ['爱情', '灾难']],
  ['流浪地球', 2019, 'PG-13', 7.9, ['科幻', '灾难']],
  ['让子弹飞', 2010, 'R', 8.9, ['剧情', '喜剧']],
  ['无间道', 2002, 'R', 9.3, ['剧情', '犯罪']],
  ['疯狂动物城', 2016, 'G', 9.2, ['动画', '喜剧']],
  ['黑暗骑士', 2008, 'PG-13', 9.2, ['动作', '犯罪']],
  ['复仇者联盟4', 2019, 'PG-13', 8.5, ['动作', '科幻']],
  ['寄生虫', 2019, 'R', 8.8, ['剧情', '悬疑']],
  ['少年派的奇幻漂流', 2012, 'PG', 9.0, ['冒险', '奇幻']],
  ['楚门的世界', 1998, 'PG', 9.4, ['剧情', '科幻']],
  ['教父', 1972, 'R', 9.3, ['剧情', '犯罪']],
  ['海上钢琴师', 1998, 'PG-13', 9.3, ['剧情', '音乐']],
  ['天空之城', 1986, 'G', 9.2, ['动画', '冒险']],
  ['大话西游之大圣娶亲', 1995, 'PG-13', 9.2, ['喜剧', '爱情']],
  ['红海行动', 2018, 'R', 8.2, ['动作', '战争']],
  ['我不是药神', 2018, 'PG-13', 9.0, ['剧情', '喜剧']],
  ['长安三万里', 2023, 'PG', 8.2, ['动画', '历史']],
  ['银河护卫队3', 2023, 'PG-13', 7.8, ['动作', '科幻']]
];

const SERIES_SEED = [
  {
    key: 'series-baiye',
    libKey: 'lib-tv',
    Name: '白夜追凶',
    ProductionYear: 2017,
    CommunityRating: 9.0,
    OfficialRating: 'TV-MA',
    Genres: ['犯罪', '悬疑', '剧情'],
    EpisodeTitles: [
      ['双生之谜', '断裂的指纹', '深夜来电', '旧案重提', '无声证词', '第一嫌疑人'],
      ['逆向追踪', '冰柜秘密', '三次心跳', '监控盲区', '伪造的时间', '真相边缘']
    ]
  },
  {
    key: 'series-titan',
    libKey: 'lib-anime',
    Name: '进击的巨人',
    ProductionYear: 2013,
    CommunityRating: 9.2,
    OfficialRating: 'TV-MA',
    Genres: ['动画', '奇幻', '动作'],
    EpisodeTitles: [
      ['致两千年后的你', '那一天', '绝望中的微光', '女型巨人', '森林深处', '反击的狼烟'],
      ['兽之巨人', '我回来了', '勇者', '白夜', '地下室', '通往自由之路']
    ]
  }
];

const OVERVIEW_TPL = [
  (n, y, g) => '《' + n + '》是一部' + y + '年的' + g + '类作品。故事从一次意外的相遇开始，主角在追寻真相的过程中逐渐看清了自己的内心。影片以克制的镜头语言收束，留下一个耐人寻味的结局。',
  (n, y, g) => '《' + n + '》讲述了一段发生在' + y + '年前后的' + g + '往事。当平静的日常被打破，几个原本毫无交集的人被迫走到一起。他们为此付出的代价，远比想象中更沉重。',
  (n, y, g) => '这部' + g + '作品以' + n + '为核心，把个人的命运放进时代的洪流里。创作者用大量细节堆叠出真实可感的氛围。最后一场对话，几乎决定了所有人的结局。',
  (n, y, g) => '《' + n + '》是一部关于选择与代价的' + g + '影片。主角在理想与现实之间反复摇摆，身边的人都因为他的一个决定改变轨迹。当所有线索汇聚到一起，他才明白自己早已没有退路。'
];

const PEOPLE_SEED = [
  ['张涵予', 'Actor'],
  ['刘德华', 'Actor'],
  ['周迅', 'Actor'],
  ['黄渤', 'Actor'],
  ['章子怡', 'Actress'],
  ['王凯', 'Actor'],
  ['陈道明', 'Actor'],
  ['廖凡', 'Actor']
];

function hslToHex(h, s, l) {
  h = ((h % 360) + 360) % 360 / 360;
  s = s / 100;
  l = l / 100;
  const hue2rgb = (p, q, t) => {
    if (t < 0) t += 1;
    if (t > 1) t -= 1;
    if (t < 1 / 6) return p + (q - p) * 6 * t;
    if (t < 1 / 2) return q;
    if (t < 2 / 3) return p + (q - p) * (2 / 3 - t) * 6;
    return p;
  };
  let r, g, b;
  if (s === 0) {
    r = g = b = l;
  } else {
    const q = l < 0.5 ? l * (1 + s) : l + s - l * s;
    const p = 2 * l - q;
    r = hue2rgb(p, q, h + 1 / 3);
    g = hue2rgb(p, q, h);
    b = hue2rgb(p, q, h - 1 / 3);
  }
  const to = (v) => Math.round(v * 255).toString(16).padStart(2, '0');
  return to(r) + to(g) + to(b);
}

function gradientFor(seed, shift) {
  const base = (seed * 37 + shift) % 360;
  return {
    c0: hslToHex(base, 58, 26),
    c1: hslToHex(base + 55, 66, 52)
  };
}

function isoDate(dayOffset) {
  const d = new Date(Date.UTC(2024, 0, 1) + dayOffset * 86400000);
  return d.toISOString().replace(/\.\d{3}Z$/, '.0000000Z');
}

function userData(positionTicks, playCount, played, favorite) {
  return {
    PlaybackPositionTicks: positionTicks,
    PlayCount: playCount,
    IsFavorite: !!favorite,
    Played: !!played,
    LastPlayedDate: positionTicks > 0 || played ? '2024-06-01T12:00:00.0000000Z' : null,
    PlayedPercentage: null,
    UnplayedItemCount: 0
  };
}

function personList(key, count) {
  const out = [];
  for (let i = 0; i < count; i++) {
    const [name, type] = PEOPLE_SEED[(key + i) % PEOPLE_SEED.length];
    out.push({
      Name: name,
      Id: md5('person-' + name),
      Role: '角色' + (i + 1),
      Type: type,
      PrimaryImageTag: md5('person-img-' + name)
    });
  }
  return out;
}

const ITEMS = [];
const byId = new Map();

function push(item) {
  ITEMS.push(item);
  byId.set(item.Id, item);
  return item;
}

function baseItem(key, name, type) {
  const Id = md5(key);
  return {
    Id,
    Name: name,
    Type: type,
    ServerId: SERVER_ID,
    SortName: name,
    ForcedSortName: null,
    _key: key,
    _imgPrimary: key + '-primary.png',
    _imgBackdrop: key + '-backdrop.png'
  };
}

// ---------- 电影 ----------
const RESUME_MOVIE_INDEX = new Set([0, 2, 5, 8, 13, 19]);

MOVIE_SEED.forEach(([name, year, rating, score, genres], i) => {
  const key = 'movie-' + String(i + 1).padStart(2, '0');
  const it = baseItem(key, name, 'Movie');
  const resume = RESUME_MOVIE_INDEX.has(i);
  Object.assign(it, {
    ProductionYear: year,
    PremiereDate: isoDate(i * 3),
    DateCreated: isoDate(i * 3),
    OfficialRating: rating,
    CommunityRating: score,
    CriticRating: 70 + (i % 25),
    Overview: OVERVIEW_TPL[i % OVERVIEW_TPL.length](name, year, genres[0]),
    RunTimeTicks: MOVIE_TICKS,
    Genres: genres.slice(),
    Taglines: [name + ' · 官方预告'],
    People: personList(i, 3 + (i % 4)),
    ImageTags: { Primary: md5(key + '-p'), Backdrop: md5(key + '-b'), Thumb: md5(key + '-t') },
    BackdropImageTags: [md5(key + '-b')],
    ParentId: LIBRARIES[0].Id,
    MediaType: 'Video',
    IsFolder: false,
    LocationType: 'FileSystem',
    Container: 'mp4',
    SupportsDirectPlay: true,
    UserData: userData(resume ? 120 * TICKS : 0, resume ? 1 : 0, resume ? false : i % 7 === 3, i % 5 === 1),
    _gradient: gradientFor(i + 1, 0)
  });
  push(it);
});

// ---------- 只支持转码的条目 ----------
{
  const key = 'movie-transcode';
  const it = baseItem(key, '转码专用测试片', 'Movie');
  Object.assign(it, {
    ProductionYear: 2024,
    PremiereDate: isoDate(90),
    DateCreated: isoDate(90),
    OfficialRating: 'PG',
    CommunityRating: 7.1,
    CriticRating: 62,
    Overview: '这是一条刻意只支持转码的测试条目：它声明 SupportsDirectPlay 为 false，客户端必须走 HLS 转码链路。用来验证客户端的转码分支是否正确请求 master.m3u8 并驱动 ExoPlayer 的 HlsMediaSource。',
    RunTimeTicks: MOVIE_TICKS,
    Genres: ['测试', '转码'],
    Taglines: ['仅转码 · Transcode Only'],
    People: personList(3, 3),
    ImageTags: { Primary: md5(key + '-p'), Backdrop: md5(key + '-b'), Thumb: md5(key + '-t') },
    BackdropImageTags: [md5(key + '-b')],
    ParentId: LIBRARIES[0].Id,
    MediaType: 'Video',
    IsFolder: false,
    LocationType: 'FileSystem',
    Container: 'mp4',
    SupportsDirectPlay: false,
    UserData: userData(0, 0, false, false),
    _gradient: gradientFor(7, 40)
  });
  push(it);
}

// ---------- 剧集 / 季 / 集 ----------
SERIES_SEED.forEach((seed, si) => {
  const seriesItem = baseItem(seed.key, seed.Name, 'Series');
  Object.assign(seriesItem, {
    ProductionYear: seed.ProductionYear,
    PremiereDate: isoDate(20 + si * 10),
    DateCreated: isoDate(20 + si * 10),
    OfficialRating: seed.OfficialRating,
    CommunityRating: seed.CommunityRating,
    CriticRating: 82,
    Overview: '《' + seed.Name + '》是一部' + seed.ProductionYear + '年的' + seed.Genres[0] + '剧集，共 2 季 12 集。故事在两条时间线之间来回切换，每一集都会揭开一点被刻意隐藏的真相。剧中人物在坚持与妥协之间反复摇摆，最终的选择出人意料。',
    RunTimeTicks: null,
    Genres: seed.Genres.slice(),
    Taglines: [seed.Name + ' · 全 2 季'],
    People: personList(si + 1, 4),
    ImageTags: { Primary: md5(seed.key + '-p'), Backdrop: md5(seed.key + '-b'), Thumb: md5(seed.key + '-t') },
    BackdropImageTags: [md5(seed.key + '-b')],
    ParentId: (si === 0 ? LIBRARIES[1] : LIBRARIES[2]).Id,
    MediaType: 'Video',
    IsFolder: true,
    LocationType: 'FileSystem',
    ChildCount: 2,
    RecursiveItemCount: 12 + 2,
    UserData: userData(0, 1, false, si === 0),
    _gradient: gradientFor(11 + si, 25)
  });
  push(seriesItem);

  seed.EpisodeTitles.forEach((titles, sIdx) => {
    const seasonNumber = sIdx + 1;
    const seasonKey = seed.key + '-s' + seasonNumber;
    const seasonItem = baseItem(seasonKey, '第 ' + seasonNumber + ' 季', 'Season');
    Object.assign(seasonItem, {
      ProductionYear: seed.ProductionYear,
      PremiereDate: isoDate(20 + si * 10 + sIdx * 5),
      DateCreated: isoDate(20 + si * 10 + sIdx * 5),
      OfficialRating: seed.OfficialRating,
      CommunityRating: seed.CommunityRating,
      Overview: seed.Name + ' 第 ' + seasonNumber + ' 季，共 6 集。',
      RunTimeTicks: null,
      Genres: seed.Genres.slice(),
      ImageTags: { Primary: md5(seed.key + '-p'), Backdrop: md5(seed.key + '-b') },
      BackdropImageTags: [md5(seed.key + '-b')],
      ParentId: seriesItem.Id,
      SeriesId: seriesItem.Id,
      SeriesName: seed.Name,
      IndexNumber: seasonNumber,
      MediaType: 'Video',
      IsFolder: true,
      LocationType: 'FileSystem',
      ChildCount: 6,
      UserData: userData(0, 0, false, false),
      _imgPrimary: seed.key + '-primary.png',
      _imgBackdrop: seed.key + '-backdrop.png',
      _gradient: gradientFor(11 + si, 25)
    });
    push(seasonItem);

    titles.forEach((title, eIdx) => {
      const epNumber = eIdx + 1;
      const epKey = seed.key + '-s' + seasonNumber + 'e' + epNumber;
      const ep = baseItem(epKey, title, 'Episode');
      const resumeEp = si === 0 && sIdx === 0 && eIdx === 1;
      const played = eIdx < 2 && sIdx === 0;
      Object.assign(ep, {
        ProductionYear: seed.ProductionYear,
        PremiereDate: isoDate(20 + si * 10 + sIdx * 5 + epNumber),
        DateCreated: isoDate(20 + si * 10 + sIdx * 5 + epNumber),
        OfficialRating: seed.OfficialRating,
        CommunityRating: seed.CommunityRating - 0.3 + ((epNumber * 7) % 10) / 20,
        CriticRating: 75,
        Overview: '第 ' + seasonNumber + ' 季第 ' + epNumber + ' 集《' + title + '》。' +
          '本集延续了前情，在推进主线案件的同时交代了一段关键回忆。' +
          '结尾的一次意外让所有人的计划都被迫提前。',
        RunTimeTicks: EPISODE_TICKS,
        Genres: seed.Genres.slice(),
        ImageTags: { Primary: md5(seed.key + '-b'), Backdrop: md5(seed.key + '-b') },
        BackdropImageTags: [md5(seed.key + '-b')],
        ParentId: seasonItem.Id,
        SeriesId: seriesItem.Id,
        SeasonId: seasonItem.Id,
        SeriesName: seed.Name,
        SeasonName: '第 ' + seasonNumber + ' 季',
        IndexNumber: epNumber,
        ParentIndexNumber: seasonNumber,
        MediaType: 'Video',
        IsFolder: false,
        LocationType: 'FileSystem',
        Container: 'mp4',
        SupportsDirectPlay: true,
        UserData: userData(resumeEp ? 65 * TICKS : 0, played ? 1 : 0, played, false),
        _imgPrimary: seed.key + '-backdrop.png',
        _imgBackdrop: seed.key + '-backdrop.png',
        _gradient: gradientFor(11 + si, 25)
      });
      push(ep);
    });
  });
});

const VIEWS = LIBRARIES.map((lib, i) => ({
  Name: lib.Name,
  ServerId: SERVER_ID,
  Id: lib.Id,
  DateCreated: isoDate(i),
  SortName: lib.Name,
  Type: 'CollectionFolder',
  CollectionType: lib.CollectionType,
  IsFolder: true,
  MediaType: 'Unknown',
  UserData: userData(0, 0, false, false),
  ImageTags: {},
  BackdropImageTags: [],
  _libraryKey: lib.key
}));

// 图片生成任务：唯一文件清单（电影/剧集各自独立，季与集复用所属剧集的图）
function imageJobs() {
  const seen = new Map();
  for (const it of ITEMS) {
    const p = it._imgPrimary;
    const b = it._imgBackdrop;
    if (!seen.has(p)) {
      seen.set(p, {
        file: p,
        width: p.indexOf('backdrop') >= 0 ? 1280 : 320,
        height: p.indexOf('backdrop') >= 0 ? 720 : 480,
        title: it.Type === 'Episode' || it.Type === 'Season' ? (it.SeriesName || it.Name) : it.Name,
        subtitle: it.Type === 'Episode' ? ('S' + it.ParentIndexNumber + 'E' + it.IndexNumber) : ('MOCK EMBY · ' + (it.Type || '')),
        gradient: it._gradient
      });
    }
    if (!seen.has(b)) {
      seen.set(b, {
        file: b,
        width: 1280,
        height: 720,
        title: it.Type === 'Episode' || it.Type === 'Season' ? (it.SeriesName || it.Name) : it.Name,
        subtitle: 'MOCK EMBY · 1280x720',
        gradient: it._gradient
      });
    }
  }
  return Array.from(seen.values());
}

module.exports = {
  TICKS,
  MOVIE_TICKS,
  EPISODE_TICKS,
  MEDIA_TICKS,
  SERVER_ID,
  TOKEN,
  PASSWORD,
  PASSWORD_MD5,
  USER,
  LIBRARIES,
  VIEWS,
  ITEMS,
  byId,
  imageJobs,
  md5,
  isoDate,
  userData
};
