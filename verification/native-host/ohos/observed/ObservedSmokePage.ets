import actron from 'libactron_observed_napi.so';

@Entry
@Component
struct ActronObservedSmoke {
  @State private status: string = 'Ready';
  @State private running: boolean = false;
  @State private phases: string[] = [];
  @State private successfulRuns: number = 0;
  private generation: number = 0;

  aboutToDisappear(): void {
    // Do not write to a disposed page. The bounded native check owns its cleanup.
    this.generation += 1;
    this.running = false;
  }

  private accept(generation: number, code: number): void {
    if (generation !== this.generation) {
      return;
    }
    switch (code) {
      case 0:
        this.phases = [...this.phases, 'Idle'];
        break;
      case 1:
        this.phases = [...this.phases, 'Loading'];
        break;
      case 2:
        this.phases = [...this.phases, 'Done'];
        break;
      case 3:
        this.successfulRuns += 1;
        this.status = 'Actron verified';
        this.running = false;
        break;
      default:
        this.status = 'Actron failed';
        this.running = false;
        break;
    }
  }

  private start(): void {
    if (this.running) {
      return;
    }
    this.generation += 1;
    const generation: number = this.generation;
    this.phases = [];
    this.running = true;
    this.status = 'Running Actron';
    try {
      const result: number = actron.startObserved((code: number) => {
        this.accept(generation, code);
      });
      if (result !== 0) {
        this.status = 'Actron busy; retry';
        this.running = false;
      }
    } catch (error) {
      this.status = 'Could not start Actron';
      this.running = false;
    }
  }

  build() {
    Column({ space: 16 }) {
      Text(this.status)
      Text('Runs: ' + this.successfulRuns)
      Text(this.phases.join(' → '))
      Button('Run Actron')
        .enabled(this.running === false)
        .onClick(() => {
          this.start();
        })
    }
    .width('100%')
    .height('100%')
    .justifyContent(FlexAlign.Center)
  }
}
