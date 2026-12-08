import { mount } from 'svelte';
import App from './App.svelte';
import './style.css';
import '@material/web/iconbutton/icon-button.js';
import '@material/web/button/filled-tonal-button.js';
mount(App, { target: document.getElementById('app')! });
