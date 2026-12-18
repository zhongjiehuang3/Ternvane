const { chromium } = require(process.env.PLAYWRIGHT_CORE || 'playwright-core')
const assert = require('node:assert/strict')
async function check() {
  const browser = await chromium.launch({ channel: 'chrome', headless: true })
  try {
    const page = await browser.newPage({
      viewport: { width: 1440, height: 985 },
      reducedMotion: 'reduce',
    })
    page.setDefaultTimeout(35000)
    const errors = []
    page.on('pageerror', e => errors.push(e.message))
    const base = process.argv[2] || 'http://127.0.0.1:8765/ternvane/'
    await page.goto(base)
    const plot = page.locator('#plot-places')
    await plot.locator('canvas').waitFor()
    await page.waitForTimeout(550)
    if (process.argv.includes('--capture')) await page.screenshot({ path: 'docs/overview.png' })
    const tools = plot.locator('../..')
    await tools.locator('[data-do=zoom-in]').click()
    const original = await plot.evaluate(el => el.style.transform)
    const bounds = await plot.locator('..').boundingBox()
    const x = bounds.x + 150,
      y = bounds.y + 120
    await page.mouse.move(x, y)
    await page.mouse.down()
    await page.mouse.move(x + 50, y + 20, { steps: 5 })
    await page.mouse.up()
    assert.notEqual(await plot.evaluate(el => el.style.transform), original)
    await tools.locator('[data-do=zoom-out]').click()
    await tools.locator('[data-do=full]').click()
    await page.waitForFunction(
      () => document.fullscreenElement || document.querySelector('.expanded')
    )
    await tools.locator('[data-do=full]').click()
    await page.waitForFunction(
      () => !document.fullscreenElement && !document.querySelector('.expanded')
    )
    console.log('PASS pan and fullscreen')
    await page.locator('a[data-route=companies]').click()
    await page.locator('[data-compare]').first().waitFor()
    for (const key of ['town', 'sic']) {
      const picker = page.locator('[data-filter=' + key + ']')
      await picker.locator('summary').click()
      const checkboxes = picker.locator('input[type=checkbox]')
      await checkboxes.nth(1).waitFor()
      await checkboxes.nth(0).check()
      await checkboxes.nth(1).check()
      const pending = page.waitForResponse(
        r =>
          r.url().includes('api/companies?') &&
          new URL(r.url()).searchParams.getAll(key).length === 2
      )
      await picker.locator('[data-do=filter-apply]').click()
      const response = await pending
      assert.equal(response.status(), 200)
      console.log(
        'PASS two ' + key + ' selections. Matching organisations',
        (await response.json()).total
      )
      await page.locator('#dashboard .card').first().waitFor()
    }
    assert.equal(await page.locator('[data-omit]').count(), 4)
    await page.locator('[data-do=clear-filters]').click()
    await page.locator('[data-compare]').first().waitFor()
    await page.locator('a[data-route=industry]').click()
    await page.locator('#plot-tree canvas').waitFor()
    const multi = page.waitForResponse(
      r => r.url().includes('api/industry?') && r.url().includes('multi=1')
    )
    await page.locator('[data-do=multi]').click()
    const result = await multi
    assert.equal(result.status(), 200)
    const groups = (await result.json()).rows
    assert.ok(groups.some(item => item.code === 'Unknown'))
    console.log('PASS multi-SIC groups including Unknown', groups.length)
    assert.deepEqual(errors, [])
  } finally {
    await browser.close()
  }
}
check().catch(e => {
  console.error(e)
  process.exitCode = 1
})
