// Verify the real shared controls in a fresh, ephemeral browser context. Never opt a visitor in.
const { chromium } = require(process.env.PLAYWRIGHT_CORE || 'playwright-core')
const assert = require('node:assert/strict')
const phase = process.argv[2]
const node = Number(process.argv[3])
const host = process.argv[4]
const candidate = true
const www = 'https://www.zhongjiehuang.com'
const app = 'https://ternvane.zhongjiehuang.com'
assert(['before', 'rollback', 'after'].includes(phase) && [1, 2, 4].includes(node) && /^[0-9.]+$/.test(host))

async function run() {
  const browser = await chromium.launch({
    channel: 'chrome',
    headless: true,
    args: [
      '--host-resolver-rules=MAP www.zhongjiehuang.com ' + host + ', MAP ternvane.zhongjiehuang.com ' + host,
      '--no-proxy-server',
      '--disable-quic'
    ]
  })
  try {
    for (const zh of [false, true]) {
      const context = await browser.newContext({
        viewport: zh ? { width: 390, height: 850 } : { width: 1440, height: 910 },
        reducedMotion: 'reduce'
      })
      await context.addCookies(
        [www, app].map(
          url => ({
            url,
            name: '__Host-zh-node',
            value: String(node),
            secure: true,
            path: undefined,
            sameSite: 'Lax'
          })
        )
      )
      const errors = [], diagnostics = [], highlights = []
      const page = await context.newPage()
      page.setDefaultTimeout(node === 4 ? 65000 : 30000)
      page.on('pageerror', e => errors.push(String(e).slice(0, 140)))
      page.on('request', r => {
        const url = new URL(r.url())
        if (url.pathname.startsWith('/_observe/')) diagnostics.push(url.pathname)
        if (url.pathname === '/api/highlights') highlights.push(r)
      })
      const home = www + (zh ? '/zh/' : '')
      for (const url of [home + '#needs', app + (zh ? '/?lang=zh' : '/') + '#/daily']) {
        const main = url.startsWith(www)
        console.log('Checking', node, url)
        const res = await page.goto(url, { waitUntil: 'domcontentloaded' })
        assert(res.ok(), url)
        assert.equal(
          await page.locator('script[src^="/_zh-node/client.js"]').first().getAttribute('data-node'),
          String(node)
        )
        await page.locator('zh-node-menu .privacy').click()
        const dlg = page.locator('zh-node-menu dialog.privacy-box[open]')
        await dlg.waitFor()
        assert.equal(await dlg.locator('a[href*="privacy.html"]').count(), 1)
        assert.equal(await dlg.locator('a[href^="mailto:"]').count(), 1)
        if (main) {
          assert.equal(await dlg.locator('.accept').count(), 1)
          await dlg.locator('.reject').click()
          assert(
            await page.evaluate(
              () =>
                !localStorage.getItem('portfolio.diagnostics') &&
                  !sessionStorage.getItem('portfolio.diagnostics.tab')
            )
          )
        } else {
          assert.equal(await dlg.locator('.accept').count(), 0)
          assert.match(await dlg.textContent(), /disabled|关闭|停用|禁用|不开启|不启用|不采集/)
        }
        await page.keyboard.press('Escape')
        if (main) {
          if (candidate) {
            await page.waitForSelector('[data-demand-list] [data-need-entry]:visible')
            const second = page.locator('[data-need]').nth(1)
            if (zh)
              await page.locator('[data-need-select]').selectOption(await second.getAttribute('data-need'))
            else await second.click()
            const panel = page.locator('[data-need-entry]:visible')
            assert.equal(await panel.count(), 1)
            assert.equal(await panel.getAttribute('data-need-entry'), await second.getAttribute('data-need'))
            assert.equal(await panel.locator('a[rel~="noreferrer"]').count(), 2)
          } else assert.equal(await page.locator('[data-need]').count(), 8)
        } else {
          await page.locator('#dashboard .report-date').first().waitFor()
          if (candidate) {
            await page.locator('details.demand-entry').first().waitFor()
            assert(await page.locator('details.demand-entry').count() > 1)
            assert.equal(await page.locator('.demand-entry[open] a[rel~="noreferrer"]').count(), 1)
          }
          await page.evaluate(() => {
            location.hash = '/quality'
          })
          await page.locator('#dashboard a[href*="nationalarchives.gov.uk"]').first().waitFor()
          if (candidate) await page.locator('.storage-trend').waitFor()
        }
        assert(
          await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth + 2),
          'page overflow: ' + url
        )
      }
      if (candidate) assert(highlights.length > 0, 'No homepage feed request')
      for (const request of highlights) {
        // The preliminary headers can still include a Referer stripped before transmission.
        const headers = await request.allHeaders()
        assert.equal(request.url(), app + '/api/highlights')
        for (const k of ['cookie', 'authorization', 'x-radar-viewer', 'referer'])
          assert(!(k in headers), 'Unexpected request header ' + k)
      }
      assert.deepEqual(errors, [])
      assert.deepEqual(diagnostics, [])
      await context.close()
      console.log(
        new Date().toISOString(),
        phase,
        node,
        zh ? 'zh-mobile' : 'en-desktop',
        'privacy dialog, opt-out, diagnostics off, notices, attribution, layout and content passed'
      )
    }
  } finally {
    await browser.close()
  }
}

run().catch(e => {
  console.error(e);
  process.exitCode = 1
})
