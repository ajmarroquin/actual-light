// Builds an end-to-end encrypted test budget on the local sync server,
// with history in the snapshot and more changes that exist only as sync
// messages. Writes expected.json with the web engine's own numbers.
import fs from 'node:fs';
import api from '@actual-app/api';

const SERVER = process.env.SERVER || 'http://127.0.0.1:5006';
const PASSWORD = process.env.PASSWORD || 'testpass';
const KEY_PASSWORD = process.env.KEY_PASSWORD || 'correct horse battery';
const dataDir = './apidata-seed';
fs.rmSync(dataDir, { recursive: true, force: true });
fs.mkdirSync(dataDir);

const lib = await api.init({ dataDir, serverURL: SERVER, password: PASSWORD });

const months = ['2026-08', '2026-09', '2026-10', '2026-11', '2026-12'];
let ids = {};

await api.runImport('Light Test', async () => {
  const checking = await api.createAccount({ name: 'Checking', offbudget: false }, 500000);
  const card = await api.createAccount({ name: 'Credit Card', offbudget: false }, 0);
  const savings = await api.createAccount({ name: 'Savings', offbudget: true }, 1000000);

  const g1 = await api.createCategoryGroup({ name: 'Everyday', is_income: false });
  const g2 = await api.createCategoryGroup({ name: 'Bills', is_income: false });
  const groceries = await api.createCategory({ name: 'Groceries', group_id: g1 });
  const dining = await api.createCategory({ name: 'Dining Out', group_id: g1 });
  const gas = await api.createCategory({ name: 'Gas', group_id: g1 });
  const fun = await api.createCategory({ name: 'Fun Money', group_id: g1 });
  const rent = await api.createCategory({ name: 'Rent', group_id: g2 });
  const phone = await api.createCategory({ name: 'Phone', group_id: g2 });
  const gifts = await api.createCategory({ name: 'Gifts', group_id: g2, hidden: true });
  const cats = await api.getCategories();
  const income = cats.find(c => c.is_income && c.name.toLowerCase().includes('income'));

  for (const m of months) {
    await api.setBudgetAmount(m, groceries, 60000);
    await api.setBudgetAmount(m, dining, 15000);
    await api.setBudgetAmount(m, gas, 8000);
    await api.setBudgetAmount(m, fun, 5000);
    await api.setBudgetAmount(m, rent, 180000);
    await api.setBudgetAmount(m, phone, 4500);
  }
  await api.setBudgetAmount('2026-09', gifts, 20000);
  // Dining rolls overspending forward from September on
  await api.setBudgetCarryover('2026-09', dining, true);
  await api.setBudgetCarryover('2026-10', dining, true);

  const tx = [];
  let day = 1;
  for (const m of months) {
    tx.push({ date: `${m}-01`, amount: 400000, payee_name: 'Employer', category: income.id });
    tx.push({ date: `${m}-02`, amount: -180000, payee_name: 'Landlord', category: rent });
    tx.push({ date: `${m}-05`, amount: -21234, payee_name: 'Grocer', category: groceries });
    tx.push({ date: `${m}-12`, amount: -45678, payee_name: 'Grocer', category: groceries });
    tx.push({ date: `${m}-15`, amount: -4499, payee_name: 'Phone Co', category: phone });
    tx.push({ date: `${m}-10`, amount: -(17000 + day * 1000), payee_name: 'Bistro', category: dining });
    day++;
  }
  // A split: groceries and fun money in one purchase
  tx.push({
    date: '2026-10-20', amount: -9000, payee_name: 'Big Box',
    subtransactions: [
      { amount: -6000, category: groceries },
      { amount: -3000, category: fun },
    ],
  });
  await api.addTransactions(checking, tx);
  await api.addTransactions(card, [
    { date: '2026-11-03', amount: -6543, payee_name: 'Fuel Stop', category: gas },
    { date: '2026-12-03', amount: -7210, payee_name: 'Fuel Stop', category: gas },
    { date: '2026-09-20', amount: -12500, payee_name: 'Gift Shop', category: gifts },
  ]);
  // Off-budget spending with a category must not count
  await api.addTransactions(savings, [
    { date: '2026-12-01', amount: -3333, payee_name: 'Grocer', category: groceries },
  ]);
  ids = { checking, card, savings, groceries, dining, gas, fun, rent, phone, gifts, income: income.id };
});

let budgets = await api.getBudgets();
const local = budgets.find(b => b.name === 'Light Test' && b.id);
console.log('budgets', budgets.map(b => [b.name, b.id, b.groupId, b.cloudFileId]));
await api.loadBudget(local.id);

// Turn on end-to-end encryption (re-uploads the file encrypted)
const res = await lib.send('key-make', { password: KEY_PASSWORD });
console.log('key-make', res);
await api.sync();

// Changes after the snapshot: these live only as sync messages
await api.addTransactions(ids.checking, [
  { date: '2026-12-13', amount: -2599, payee_name: 'Bistro', category: ids.dining },
  { date: '2026-12-13', amount: -1234, payee_name: 'Corner Store', category: ids.groceries },
]);
await api.setBudgetAmount('2026-12', ids.fun, 7500);
await api.setBudgetCarryover('2026-11', ids.fun, true);
const novTx = await api.getTransactions(ids.checking, '2026-11-12', '2026-11-12');
await api.deleteTransaction(novTx[0].id);
await api.sync();

budgets = await api.getBudgets();
const remote = budgets.find(b => b.name === 'Light Test');
const expected = { groupId: remote.groupId, cloudFileId: remote.cloudFileId, ids, months: {} };
for (const m of ['2026-11', '2026-12']) {
  const bm = await api.getBudgetMonth(m);
  const balances = {};
  for (const g of bm.categoryGroups) {
    for (const c of g.categories) {
      if (!c.is_income) balances[c.name] = { id: c.id, balance: c.balance, budgeted: c.budgeted, spent: c.spent };
    }
  }
  expected.months[m] = balances;
}
fs.writeFileSync('expected.json', JSON.stringify(expected, null, 2));
console.log(JSON.stringify(expected.months['2026-12'], null, 1));
await api.shutdown();
