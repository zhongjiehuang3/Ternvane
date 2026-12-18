// Use Playwright Core with a local Google Chrome installation. No saved browser profile.
const assert = require('node:assert/strict')
const { chromium } = require(process.env.PLAYWRIGHT_CORE || 'playwright-core')
const base = (process.argv[2] || 'http://127.0.0.1:8765/ternvane/').replace(/\/?$/, '/')
const sections = [
  'overview',
  'sponsorship',
  'geographic',
  'industry',
  'salary',
  'financial',
  'growth',
  'risks',
  'ranking',
  'companies',
  'replay',
  'daily',
  'quality',
  'settings',
]
async function run() {
  const browser = await chromium.launch({
    ...(process.env.CHROME_PATH
      ? { executablePath: process.env.CHROME_PATH }
      : { channel: 'chrome' }),
    headless: true,
  })
  const errors = []
  try {
    const view = await browser.newContext({
      viewport: { width: 1440, height: 970 },
      reducedMotion: 'reduce',
    })
    let page
    async function fresh() {
      if (page) await page.close()
      page = await view.newPage()
      page.setDefaultTimeout(70000)
      page.on('pageerror', e => {
        errors.push(e.message)
        console.error('pageerror', e.message)
      })
      page.on('console', m => {
        if (m.type() === 'error') console.error('console', m.text().slice(0, 160))
      })
      page.on('response', r => {
        if (r.status() >= 400) errors.push([r.url(), r.status()])
      })
      page.on('crash', () => errors.push('renderer crashed'))
    }
    async function loaded() {
      await page.waitForSelector(
        '#dashboard .card, #dashboard .metrics, #dashboard > .empty, #dashboard .notice.error'
      )
      assert.equal(await page.locator('.notice.error').count(), 0)
    }
    async function go(name) {
      const start = Date.now()
      await page.goto(base + '#/' + name)
      await page.waitForFunction(
        s =>
          location.hash === '#/' + s &&
          document.querySelector('#announcer').textContent ===
            document.querySelector('h1')?.textContent + ' loaded',
        name
      )
      await loaded()
      await page.waitForTimeout(120)
      const count = await page.locator('canvas').count()
      console.log(name, count + ' canvases', Date.now() - start + 'ms')
    }
    await fresh()
    await page.goto(base + '#/overview')
    await loaded()
    const language = page.locator('[data-language]').first()
    assert.equal(await page.locator('html').getAttribute('lang'), 'en-GB')
    await language.click()
    await page.waitForSelector('html[lang="zh-CN"]')
    await loaded()
    assert.equal(await page.locator('h1').innerText(), '市场总览')
    assert.equal(new URL(page.url()).hash, '#/overview')
    await language.click()
    await page.waitForSelector('html[lang="en-GB"]')
    await loaded()
    assert.equal(await page.locator('h1').innerText(), 'Market Overview')
    if (process.argv.includes('--language-only')) {
      assert.deepEqual(errors, [])
      console.log('PASS English and Chinese navigation')
      return
    }
    if (!process.argv.includes('--interactions-only')) {
      for (const name of sections) {
        await fresh()
        await go(name)
        if (name === 'overview') assert.ok((await page.locator('canvas').count()) >= 3)
      }
    }
    if (process.argv.includes('--pages-only')) {
      assert.deepEqual(errors, [])
      console.log('PASS fourteen navigation modules')
      return
    }
    await fresh()
    await go('overview')
    await page.click('#theme-toggle')
    await loaded()
    assert.equal(await page.locator('html').getAttribute('data-theme'), 'light')
    await page.locator('[data-do="zoom-in"]').first().click()
    assert.match(await page.locator('#plot-places').getAttribute('style'), /scale\(1\.5\)/)
    await page.locator('[data-do="zoom-out"]').first().click()
    const download = async (action, suffix) => {
      const pending = page.waitForEvent('download')
      await page
        .locator('[data-do="' + action + '"]')
        .first()
        .click()
      const file = await pending
      assert.ok(file.suggestedFilename().endsWith(suffix))
      assert.equal(await file.failure(), null)
    }
    await download('png', '.png')
    await download('export', '.csv')
    console.log('Theme, zoom, PNG and CSV passed')
    await fresh()
    await go('salary')
    const oldCount = Number(
      (await page.locator('.metric strong').first().innerText()).replaceAll(',', '')
    )
    const input = async (selector, value) => {
      await page.locator(selector).evaluate((el, n) => {
        el.value = n
        el.dispatchEvent(new Event('input', { bubbles: true }))
      }, value)
    }
    const event = page.waitForResponse(
      r => r.url().includes('api/salary?') && r.url().includes('threshold=70000')
    )
    await input('#salary-range', '70000')
    const higher = await (await event).json()
    assert.ok(higher.over <= oldCount)
    await page.waitForFunction(
      count =>
        Number(document.querySelector('.metric strong')?.textContent.replaceAll(',', '')) === count,
      higher.over
    )
    console.log('Wage filter', oldCount, '->', higher.over)
    await fresh()
    await go('ranking')
    const ranked = page.waitForResponse(
      r => r.url().includes('api/ranking?') && r.url().includes('weights=30')
    )
    await input('[data-weight="0"]', '30')
    const scores = await (await ranked).json()
    assert.ok(scores.rated >= 0)
    console.log('Custom weights', scores.rated, 'rated')
    await fresh()
    await go('companies')
    const name = await page.locator('.company-name').first().innerText()
    const star = page.locator('[data-star]').first()
    await star.click()
    await page.waitForSelector('[data-star][aria-pressed="true"]')
    await star.click()
    await page.waitForSelector('[data-star][aria-pressed="false"]')
    await page.locator('[data-compare]').first().click()
    await page.locator('[data-compare]').nth(1).click()
    await page.locator('a[href="#/compare"]').click()
    await page.getByText('Side-by-side disclosures').waitFor()
    assert.ok((await page.locator('#dashboard').innerText()).includes(name))
    await page.locator('.company-name').first().click()
    await page
      .getByText('Sources and matching')
      .waitFor({ timeout: 25000 })
      .catch(async e => {
        console.error(
          page.url(),
          await page
            .locator('#dashboard')
            .innerText()
            .then(t => t.slice(0, 300))
        )
        throw e
      })
    console.log('Watchlist, comparison and drill-through passed')
    await fresh()
    await go('companies')
    await page.locator('[name=q]').fill('Sheffield')
    await page.locator('[data-do=search]').click()
    await page.waitForFunction(() =>
      document.querySelector('.company-name')?.textContent.toLowerCase().includes('sheffield')
    )
    await fresh()
    await go('replay')
    await page.locator('[data-field=date]').fill('2014-01-01')
    await page.locator('[data-field=date]').press('Tab')
    await page.getByText('No validated register publication exists on this date.').waitFor()
    await fresh()
    await page.setViewportSize({ width: 393, height: 852 })
    await go('overview')
    assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth))
    await page.click('#mobile-menu')
    await page.locator('.nav-open a[data-route=quality]').waitFor()
    assert.deepEqual(errors, [])
    console.log('PASS search, missing snapshot, narrow layout and browser error checks')
  } finally {
    await browser.close()
  }
}
run().catch(e => {
  console.error(e)
  process.exitCode = 1
})
