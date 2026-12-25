/*
 * @name 浮光桥接自检
 * @description 不是第三方音源：只验宿主注入的 lx.request / on / send / utils 是否可用。
 *              promise 与回调两种 request 风格各走一次，最后回一条网易整首直链。
 * @version 1.0.0
 * @author fanqie
 */
(async function () {
  const { EVENT_NAMES, on, send, request, utils } = globalThis.lx

  // 真脚本都是加载时直接 send(inited)（不是等宿主发事件），这里跟它们一致。
  send(EVENT_NAMES.inited, {
    status: true,
    openDevTools: false,
    sources: { wy: { name: '网易云音乐', type: 'music', actions: ['musicUrl'], qualitys: ['128k', '320k'] } },
  })

  on(EVENT_NAMES.request, async function (evt) {
    if (evt.action !== 'musicUrl') return ''
    const info = evt.info || {}
    const name = (info.musicInfo && info.musicInfo.name) || '晴天'
    const singer = (info.musicInfo && info.musicInfo.singer) || '周杰伦'
    const headers = { Referer: 'https://music.163.com', 'User-Agent': 'Mozilla/5.0' }

    // ① promise 风格
    const searchBody = await request(
      'https://music.163.com/api/search/get/web?s=' + encodeURIComponent(name + ' ' + singer) + '&type=1&limit=1',
      { method: 'GET', headers: headers, timeout: 8000 },
    )
    const song = JSON.parse(searchBody).result.songs[0]

    // ② 回调风格（脚本里两种都在用，桥接必须都支持）
    const callbackStyle = await new Promise(function (resolve) {
      request(
        'https://music.163.com/api/song/lyric?id=' + song.id + '&lv=1&kv=1&tv=-1',
        { method: 'GET', headers: headers, timeout: 8000 },
        function (err, resp, body) {
          resolve(err ? '' : body)
        },
      )
    })

    // ③ utils + web 全局：md5 / base64 / Buffer / btoa（脚本做签名全靠这些）
    const md5 = utils.crypto.md5('fanqie')
    const b64 = utils.buffer.bufToString(utils.buffer.from('fanqie', 'utf8'), 'base64')
    const bufStr = Buffer.from('fanqie', 'utf8').toString('base64')
    const nativeBtoa = btoa('fanqie')
    if (!Buffer.isBuffer(Buffer.from('x'))) throw new Error('Buffer.isBuffer 不通')

    const urlBody = await request(
      'https://music.163.com/api/song/enhance/player/url?ids=%5B' + song.id + '%5D&br=320000',
      { method: 'GET', headers: headers, timeout: 8000 },
    )
    const url = JSON.parse(urlBody).data[0].url
    if (!url) throw new Error('网易没给整首（songId=' + song.id + '）')
    if (!md5 || !b64 || !callbackStyle) throw new Error('utils/回调桥接没通')
    if (!bufStr || bufStr !== b64 || nativeBtoa !== b64) throw new Error('Buffer/btoa 桥接不通')
    return url
  })
})()
