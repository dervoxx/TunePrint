// The analyser sees the original signal; the gain node controls only this player's output.
export class RoundAudio {
    constructor() {
        this.media = new Audio();
        this.media.crossOrigin = 'anonymous';
        const saved = localStorage.getItem('tuneprint.volume');
        this.volume = saved !== null && Number.isFinite(Number(saved)) ? Math.min(100,Math.max(0,Number(saved))) : 100;
        this.media.volume = this.volume / 100;
        this.levels = new Float32Array(24);
    }

    async enable() {
        const Context = window.AudioContext || window.webkitAudioContext;
        if (!Context) return;
        if (!this.context) {
            this.context = new Context();
            const source = this.context.createMediaElementSource(this.media);
            this.analyser = this.context.createAnalyser();
            this.analyser.fftSize = 2048;
            this.analyser.maxDecibels = -8;
            this.analyser.smoothingTimeConstant = 0.25;
            this.bins = new Uint8Array(this.analyser.frequencyBinCount);
            this.samples = new Float32Array(this.analyser.fftSize);
            this.gain = this.context.createGain();
            source.connect(this.analyser).connect(this.gain).connect(this.context.destination);
            this.media.volume = 1;
            this.gain.gain.value = this.volume / 100;
        }
        if (this.context.state !== 'running') await this.context.resume();
    }

    setVolume(percent) {
        this.volume = Math.round(Math.min(100,Math.max(0,percent)));
        if (this.gain) this.gain.gain.setTargetAtTime(this.volume/100,this.context.currentTime,0.012);
        else this.media.volume = this.volume/100;
        localStorage.setItem('tuneprint.volume',String(this.volume));
    }

    draw() {
        const canvas = document.querySelector('.wave canvas');
        if (!canvas || !this.analyser || this.media.paused) return;
        this.analyser.getByteFrequencyData(this.bins);
        this.analyser.getFloatTimeDomainData(this.samples);
        let sumSquares = 0;
        for (const sample of this.samples) sumSquares += sample * sample;
        const loudness = Math.min(1, 2.8 * Math.sqrt(sumSquares / this.samples.length));
        // Keep quiet listening levels legible while preserving the recording's dynamics.
        const gain = this.volume === 0 ? 0 : .45 + .55 * Math.sqrt(this.volume / 100);
        const step = this.context.sampleRate / this.analyser.fftSize;
        for (let i=0; i<this.levels.length; i++) {
            const lo = Math.min(this.bins.length-1, Math.floor(45 * Math.pow(240,i/24) / step));
            const hi = Math.min(this.bins.length, Math.max(lo+1,Math.ceil(45 * Math.pow(240,(i+1)/24) / step)));
            let energy = 0;
            for (let bin=lo; bin<hi; bin++) energy += (this.bins[bin]/255)**2;
            this.levels[i] = Math.min(1, 1.5 * Math.sqrt(energy/(hi-lo))) * loudness * gain;
        }
        if (canvas.offsetWidth) {
            const scale = window.devicePixelRatio || 1;
            const width = Math.round(canvas.clientWidth*scale);
            const height = Math.round(canvas.clientHeight*scale);
            if(canvas.width!==width || canvas.height!==height){canvas.width=width;canvas.height=height;}
            const ctx=canvas.getContext('2d');
            ctx.clearRect(0,0,width,height);
            ctx.fillStyle=getComputedStyle(canvas).color;
            const slot=width / this.levels.length;
            this.levels.forEach((value,i)=>{
                const h=Math.max(3*scale,value*height);
                const bar = Math.max(1, .45*slot);
                ctx.beginPath();
                ctx.roundRect((i+.275)*slot,(height-h)/2,bar,h,Math.min(bar,h)/2);
                ctx.fill();
            });
        }
    }
}
