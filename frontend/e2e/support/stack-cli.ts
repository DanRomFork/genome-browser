import { buildProbe, down, up } from './stack.ts'

const command = process.argv[2]
if (command === 'up') {
  buildProbe()
  await up()
} else if (command === 'down') {
  down()
} else {
  console.error('usage: node e2e/support/stack-cli.ts up|down')
  process.exit(2)
}
