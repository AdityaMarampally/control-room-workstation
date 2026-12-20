const { chromium } = require('../../meeting-assistant/node_modules/playwright')
const assert = require('node:assert/strict')
;(async () => {
  const browser = await chromium.launch({ channel: 'msedge', headless: true })
  try {
    const page = await browser.newPage()
    const errors = []
    page.on('pageerror', error => errors.push(error.message))
    const base = 'http://127.0.0.1:8742'
    async function deal(project, kind) {
      const eventId = require('node:crypto').randomUUID()
      const reply = await page.request.post(base+'/api/deals', {
        data: { eventId, project, kind, target: 'Contoso Ltd', desk: 'Equities' }
      })
      assert.ok(reply.ok())
      for (let i = 0; i < 200; i++) {
        const state = await (await page.request.get(base+'/api')).json()
        if (state.runs.some(run => run.deal.eventId === eventId)) return eventId
        await page.waitForTimeout(300)
      }
      throw new Error('Kafka did not deliver the fixture')
    }
    const baseline = await deal('Lark', 'NEW')
    const falcon = await deal('Falcon', 'NEW')
    assert.ok((await page.request.post(base+'/api/deals/'+falcon, {data:{action:'RESTRICT'}})).ok())
    await page.goto(base+'/workbench.html')
    await page.locator('#baseline option[value="'+baseline+'"]').waitFor({ state:'attached' })
    await page.selectOption('#baseline',baseline)
    const versionResponse=page.waitForResponse(r=>r.url().endsWith('/api/deals')&&r.request().method()==='POST')
    await page.getByRole('button',{name:'Queue protected edit'}).click()
    const submitted=await (await versionResponse).json()
    const lark=submitted.queued||submitted.deal.eventId
    await page.locator('#event option[value="'+lark+'"]').waitFor({state:'attached'})
    async function run(mode, expected, { event, lag=false, target } = {}) {
      await page.selectOption('#scenario', mode)
      if (event) await page.selectOption('#event', event)
      if (target) await page.fill('#target', target)
      if (await page.locator('#lag').isVisible()) await page.locator('#lag').setChecked(lag)
      const pending=page.waitForResponse(r=>r.url().endsWith('/api/workbench') && r.request().method()==='POST')
      await page.click('#run')
      const response=await pending
      const result=await response.json()
      assert.ok(response.ok(), JSON.stringify(result))
      assert.equal(result.status, expected, JSON.stringify(result))
      await page.locator('#status').getByText(expected,{exact:true}).or(page.locator('#status').filter({hasText:expected})).waitFor()
      console.log(mode, expected)
      return result
    }
    const triage = await run('TRIAGE','COMPLETE',{event:lark})
    assert.deepEqual(triage.addedSecurities,['BCN-EQ'])
    assert.deepEqual(triage.removedSecurities,['CTSO-EQ','CTSO-2031'])
    assert.equal(triage.change.beforeEventId,baseline)
    assert.match(triage.newRelatedDeals.join(','),/Harbor/)
    await run('TRIAGE','INCOMPLETE',{event:lark,lag:true})
    await run('TRIAGE','COMPLETE',{event:lark})
    await page.getByRole('button',{name:'Approve assessment'}).click()
    await page.getByText('Saved · APPROVE',{exact:true}).waitFor()
    await run('SUGGEST','COMPLETE',{event:falcon})
    await run('CROSSING','COMPLETE',{event:falcon})
    await run('END_CHECK','COMPLETE',{event:falcon})
    await run('SEARCH','COMPLETE')
    await run('AUDIT','COMPLETE')
    await run('QUALITY','INCOMPLETE',{target:'Contoso Labs',lag:true})
    await run('VERIFY','COMPLETE',{target:'Contoso Ltd'})
    await run('WHAT_IF','COMPLETE',{event:falcon})
    await run('RECONCILE','INCOMPLETE',{lag:true})
    assert.deepEqual(errors,[])
  } finally { await browser.close() }
})().catch(error=>{console.error(error);process.exitCode=1})
